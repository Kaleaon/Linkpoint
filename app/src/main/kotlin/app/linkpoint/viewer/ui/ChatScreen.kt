package app.linkpoint.viewer.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ChatAnnouncementCoalescer
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LinkpointBadge
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

private val chatTimeFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(host: ViewerHost) {
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val chat by host.session.chat.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val target by host.imTarget.collectAsState()
    val groupTarget by host.groupTarget.collectAsState()
    val conferenceTarget by host.conferenceTarget.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_CHAT] ?: "local"
    val chatTabTarget by host.chatTabTarget.collectAsState()
    val coalescer = remember { ChatAnnouncementCoalescer() }
    var liveAnnouncement by remember { mutableStateOf("") }
    var pendingVersion by remember { mutableIntStateOf(0) }

    DisposableEffect(host) {
        host.setChatScreenVisible(true)
        onDispose { host.setChatScreenVisible(false) }
    }

    LaunchedEffect(target) {
        if (target != null) host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
    }
    LaunchedEffect(conferenceTarget) {
        if (conferenceTarget != null) host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
    }
    LaunchedEffect(groupTarget) {
        if (groupTarget != null) host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
    }
    LaunchedEffect(chatTabTarget) {
        chatTabTarget?.let { (_, requestedMode) ->
            val subViewId = when (requestedMode.coerceIn(0, 2)) {
                1 -> "im"
                2 -> "group"
                else -> "local"
            }
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, subViewId)
            host.chatTabTarget.value = null
        }
    }
    LaunchedEffect(activeSubView) {
        if (activeSubView == "local") {
            host.session.markLocalChatRead()
            host.backgroundNotifications.clearLocalChat()
        }
    }
    LaunchedEffect(activeSubView, chatUnread.localCount) {
        if (activeSubView == "local" && chatUnread.localCount > 0) {
            host.session.markLocalChatRead()
        }
    }

    LaunchedEffect(chat, mutedIds) {
        if (coalescer.ingest(chat, mutedIds)) {
            val now = System.currentTimeMillis()
            val immediate = coalescer.flush(now)
            if (immediate != null) {
                liveAnnouncement = immediate
            } else {
                pendingVersion++
            }
        }
    }

    LaunchedEffect(pendingVersion) {
        if (coalescer.hasPending) {
            val waitMs = coalescer.remainingDelayMs(System.currentTimeMillis())
            if (waitMs > 0L) delay(waitMs)
            coalescer.flush(System.currentTimeMillis(), force = true)?.let {
                liveAnnouncement = it
            }
        }
    }

    var showPresenceDialog by rememberSaveable { mutableStateOf(false) }
    var showLogsSheet by rememberSaveable { mutableStateOf(false) }
    val incomingVoiceCall by host.session.incomingVoiceCall.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingCallAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            host.session.voice.setMicrophoneMuted(true)
        }
        val action = pendingCallAction
        pendingCallAction = null
        action?.invoke()
    }

    Box(Modifier.fillMaxSize()) {
        if (liveAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(liveAnnouncement),
            )
        }
        Column(Modifier.fillMaxSize()) {
            if (!isConnected) {
                SimulatorReconnectingBanner(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    testTag = "chat_reconnecting_banner",
                )
            }
            val isIncomingCallRinging by host.isIncomingCallRinging.collectAsState()
            val pendingCall = incomingVoiceCall
            if (pendingCall != null) {
                IncomingVoiceCallBanner(
                    call = pendingCall,
                    onAccept = {
                        host.incomingCallRingtone.stop()
                        val acceptAction = {
                            scope.launch {
                                try {
                                    host.session.acceptVoiceCall(pendingCall)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                }
                            }
                            Unit
                        }
                        val hasMic = ContextCompat.checkSelfPermission(
                            ctx,
                            Manifest.permission.RECORD_AUDIO,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            acceptAction()
                        } else {
                            pendingCallAction = acceptAction
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onDecline = {
                        host.incomingCallRingtone.stop()
                        scope.launch {
                            try {
                                host.session.declineVoiceCall(pendingCall)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    },
                    isRinging = isIncomingCallRinging,
                    onSilence = {
                        host.silenceIncomingCallRingtone()
                    },
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PresenceStatusChip(
                        host = host,
                        onClick = { showPresenceDialog = true },
                    )
                    Spacer(Modifier.weight(1f))
                    ThemedHudChip(
                        label = "Logs",
                        icon = Icons.Filled.History,
                        checked = showLogsSheet,
                        onClick = { showLogsSheet = true },
                        modifier = Modifier.testTag("chat_open_logs_chip"),
                    )
                }
            }
            when (activeSubView) {
                "local" -> LocalChat(
                    host = host,
                    lines = chat.filter { it.kind == ChatKind.LOCAL || it.kind == ChatKind.OBJECT_IM || it.kind == ChatKind.SYSTEM },
                    isConnected = isConnected,
                    onOpenFullLog = { showLogsSheet = true },
                )

                "im" -> Messages(
                    host = host,
                    ims = chat.filter { it.kind == ChatKind.IM },
                    target = target,
                    isConnected = isConnected,
                    conferenceTarget = conferenceTarget,
                    onOpenFullLog = { showLogsSheet = true },
                )

                else -> GroupsChat(
                    host = host,
                    groupTarget = groupTarget,
                    isConnected = isConnected,
                    onOpenFullLog = { showLogsSheet = true },
                )
            }
        }
    }

    if (showPresenceDialog) {
        PresenceSettingsDialog(
            host = host,
            onDismiss = { showPresenceDialog = false },
        )
    }
    if (showLogsSheet) {
        ChatLogHistorySheet(
            host = host,
            onDismiss = { showLogsSheet = false },
            onOpenLocal = {
                showLogsSheet = false
                host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "local")
            },
            onOpenIm = { peerId, peerName ->
                showLogsSheet = false
                host.imTarget.value = peerId to peerName
                host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
            },
            onOpenGroup = { groupId, groupName ->
                showLogsSheet = false
                host.groupTarget.value = groupId to groupName
                host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
            },
        )
    }
}

/**
 * Compact IM / Group Chat panel hosted inside [app.linkpoint.viewer.BubbleChatActivity] for
 * Android 11+ floating chat bubbles. Reuses [Messages] and [GroupsChat] directly against the
 * live [ViewerHost] without starting [app.linkpoint.viewer.MainActivity] or any 3D Filament surface.
 */
@Composable
internal fun BubbleChatPanel(
    host: ViewerHost,
    deepLink: NotificationDeepLink?,
    onOpenInFullApp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chat by host.session.chat.collectAsState()
    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    val isGroup = deepLink?.destination == NotificationDestination.GROUP_CHAT
    val targetPair = remember(deepLink) {
        val targetId = deepLink?.targetId ?: return@remember null
        targetId to (deepLink.displayName?.takeIf { it.isNotBlank() } ?: "—")
    }
    val headerTitle = deepLink?.displayName?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.bubble_chat_title_default)

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("bubble_chat_panel"),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ThemedButton(
                    onClick = onOpenInFullApp,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier.testTag("bubble_chat_open_in_app_button"),
                ) {
                    Text(stringResource(R.string.bubble_chat_open_in_app))
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (connectionState == ConnectionState.DISCONNECTED) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bubble_chat_disconnected_banner"),
            ) {
                Text(
                    text = stringResource(R.string.bubble_chat_disconnected_banner),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (isGroup) {
                GroupsChat(
                    host = host,
                    groupTarget = targetPair,
                    isConnected = isConnected,
                    clearNotificationOnOpen = false,
                )
            } else {
                Messages(
                    host = host,
                    ims = chat.filter { it.kind == ChatKind.IM },
                    target = targetPair,
                    isConnected = isConnected,
                    clearNotificationOnOpen = false,
                )
            }
        }
    }
}

@Composable
private fun LocalChat(
    host: ViewerHost,
    lines: List<ChatEntry>,
    isConnected: Boolean,
    onOpenFullLog: () -> Unit,
) {
    val mutedIds by host.session.mutedIds.collectAsState()
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var range by rememberSaveable { mutableStateOf(LocalChatRange.SAY) }
    var inputFocused by remember { mutableStateOf(false) }
    var slashStatusAnnouncement by remember { mutableStateOf("") }
    var slashErrorAnnouncement by remember { mutableStateOf("") }
    var commandError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isConnected) {
        if (isConnected && commandError == disconnectedMsg) {
            commandError = null
        }
    }

    LaunchedEffect(text, inputFocused) {
        val shouldType = inputFocused && text.isNotBlank() && !text.trimStart().startsWith("/")
        if (shouldType) {
            host.session.setLocalChatTyping(true)
            delay(TYPING_IDLE_TIMEOUT_MS)
            host.session.setLocalChatTyping(false)
        } else {
            host.session.setLocalChatTyping(false)
        }
    }
    DisposableEffect(host) {
        onDispose {
            host.session.setLocalChatTyping(false)
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (slashStatusAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(slashStatusAnnouncement)
                    .testTag("local_chat_slash_status"),
            )
        }
        if (slashErrorAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointAssertiveAlert(slashErrorAnnouncement)
                    .testTag("local_chat_slash_error"),
            )
        }
        val transcriptMessages = remember(lines) { lines.map(ChatEntry::toTranscriptMessage) }
        TranscriptList(
            messages = transcriptMessages,
            emptyMessage = "Nothing yet.",
            clipboardLabel = "Chat Message",
            rowTestTagPrefix = "chat_message_row_",
            modifier = Modifier.weight(1f),
            selfId = host.session.selfId,
            mutedIds = mutedIds,
            onToggleBlock = { id, name, isObject, currentlyMuted ->
                val _ = runConnectedSessionAction(
                    session = host.session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { commandError = it },
                ) {
                    if (currentlyMuted) {
                        host.session.unmuteEntity(id, name)
                    } else {
                        host.session.muteEntity(id, name, isObject = isObject)
                    }
                }
            },
            onOpenProfile = { id, name -> host.openProfile(id, name) },
            onTeleportLandmark = { dest ->
                host.teleportToLocation(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
            },
            onViewLandmarkOnMap = host::openLocationOnMap,
            onSaveLandmark = host::saveLandmarkDestination,
            onLinkClick = { uri, sender -> host.handleViewerUri(uri, sourceLabel = sender) },
            resolveAgentName = { host.session.knownName(it) },
            resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
            onOpenFullLog = onOpenFullLog,
        )
        val cs = MaterialTheme.colorScheme
        val layout = LocalLinkpointLayout.current
        Composer(
            text = text,
            onText = {
                text = it
                commandError = null
            },
            hint = when (range) {
                LocalChatRange.SAY -> "Say nearby (or /tp, /home…)"
                LocalChatRange.SHOUT -> "Shout to region (or /tp, /home…)"
                LocalChatRange.WHISPER -> "Whisper nearby (or /tp, /home…)"
            },
            errorMessage = commandError,
            onFocusChange = { focused ->
                inputFocused = focused
                host.worldInput.textInputFocused = focused
            },
            leadingControl = {
                val pillShape = MaterialTheme.shapes.small
                val pillBg = when (range) {
                    LocalChatRange.SAY -> cs.surfaceContainerHigh
                    LocalChatRange.SHOUT -> cs.tertiaryContainer
                    LocalChatRange.WHISPER -> cs.secondaryContainer
                }
                val pillFg = when (range) {
                    LocalChatRange.SAY -> cs.onSurfaceVariant
                    LocalChatRange.SHOUT -> cs.onTertiaryContainer
                    LocalChatRange.WHISPER -> cs.onSecondaryContainer
                }
                val pillBorder = when (range) {
                    LocalChatRange.SAY -> cs.outlineVariant
                    LocalChatRange.SHOUT -> cs.tertiary
                    LocalChatRange.WHISPER -> cs.secondary
                }
                val nextRange = range.next()
                Surface(
                    shape = pillShape,
                    color = pillBg,
                    border = BorderStroke(layout.borderWidth, pillBorder),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(pillShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Switch to ${nextRange.shortLabel} range",
                            onClick = { range = range.next() },
                        )
                        .semantics {
                            contentDescription = "${range.shortLabel} mode enabled. Tap to switch to ${nextRange.shortLabel}."
                        }
                        .testTag("chat_shout_switch"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Campaign,
                            contentDescription = null,
                            tint = pillFg,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = range.shortLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (range != LocalChatRange.SAY) FontWeight.Bold else FontWeight.Medium,
                            color = pillFg,
                            maxLines = 1,
                        )
                    }
                }
            },
        ) {
            host.session.setLocalChatTyping(false)
            when (val result = dispatchChatOrSlashCommand(host, text, range, scope)) {
                SlashCommandDispatchResult.Ignored -> {
                    commandError = validateSlashCommandError(text, range)
                }

                SlashCommandDispatchResult.ChatSent -> {
                    slashErrorAnnouncement = ""
                    commandError = null
                    text = ""
                }

                is SlashCommandDispatchResult.Status -> {
                    slashErrorAnnouncement = ""
                    slashStatusAnnouncement = result.message
                    commandError = null
                    text = ""
                }

                is SlashCommandDispatchResult.Error -> {
                    slashErrorAnnouncement = result.message
                    commandError = result.message
                    if (result.clearInput) text = ""
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Messages(
    host: ViewerHost,
    ims: List<ChatEntry>,
    target: Pair<UUID, String>?,
    isConnected: Boolean,
    conferenceTarget: Pair<UUID, String>? = null,
    clearNotificationOnOpen: Boolean = true,
    onOpenFullLog: (() -> Unit)? = null,
) {
    val mutedIds by host.session.mutedIds.collectAsState()
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val offers by host.session.offers.collectAsState()
    val conferenceSessions by host.session.conferenceSessions.collectAsState()
    val conferenceChat by host.session.conferenceChat.collectAsState()
    val me = host.session.selfId
    val knownNames by host.session.knownNames.collectAsState()
    val friends by host.session.friends.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val unreadIms = chatUnread.imCounts
    val unreadConferences = chatUnread.conferenceCounts
    var openId by remember { mutableStateOf<UUID?>(null) }
    var openName by remember { mutableStateOf("") }
    var openConferenceId by remember { mutableStateOf<UUID?>(null) }
    val conferenceInvites = remember(offers) {
        offers.filterIsInstance<PendingOffer.ConferenceInvitation>()
    }
    val sortedConferences = remember(conferenceSessions, conferenceChat) {
        conferenceSessions.values.sortedByDescending { conf ->
            conferenceChat[conf.sessionId]?.lastOrNull()?.timestampMs ?: conf.startedAtMs
        }
    }
    LaunchedEffect(target) {
        target?.let {
            openConferenceId = null
            openId = it.first
            openName = it.second
            host.imTarget.value = null
        }
    }
    LaunchedEffect(conferenceTarget) {
        conferenceTarget?.let { (confId, _) ->
            openId = null
            openConferenceId = confId
            host.conferenceTarget.value = null
        }
    }
    LaunchedEffect(openId, clearNotificationOnOpen) {
        if (clearNotificationOnOpen) {
            openId?.let { host.backgroundNotifications.clearPrivateIm(it) }
        }
    }
    LaunchedEffect(openConferenceId, clearNotificationOnOpen) {
        openConferenceId?.let { confId ->
            if (clearNotificationOnOpen) {
                host.backgroundNotifications.clearConferenceChat(confId)
            }
            host.session.markConferenceRead(confId)
        }
    }
    LaunchedEffect(openConferenceId, conferenceSessions) {
        val cid = openConferenceId
        if (cid != null && !conferenceSessions.containsKey(cid)) {
            openConferenceId = null
        }
    }

    val threads = remember(ims, offers, openId, openName, me) {
        buildImThreadSummaries(
            ims = ims,
            offers = offers,
            openPeerId = openId,
            openPeerName = openName,
            selfId = me,
        )
    }

    val id = openId
    val activeConfId = openConferenceId
    val look = LocalLinkpointLook.current

    Column(Modifier.fillMaxSize()) {
        if (look.look.chips && (threads.isNotEmpty() || sortedConferences.isNotEmpty())) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("im_thread_switcher_strip"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (conf in sortedConferences) {
                        val isActive = activeConfId == conf.sessionId
                        ThemedHudChip(
                            label = conf.title,
                            icon = Icons.Filled.Groups,
                            selected = isActive,
                            role = Role.Tab,
                            onClick = {
                                openId = null
                                openConferenceId = conf.sessionId
                            },
                            modifier = Modifier.testTag("conference_thread_chip_${conf.sessionId}"),
                        )
                    }
                    for (thread in threads) {
                        val isActive = id == thread.peerId && activeConfId == null
                        ThemedHudChip(
                            label = if (thread.hasPendingLure) "${thread.peerName} · TP" else thread.peerName,
                            selected = isActive,
                            role = Role.Tab,
                            accent = if (thread.hasPendingLure && !isActive) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            onClick = {
                                openConferenceId = null
                                openId = thread.peerId
                                openName = thread.peerName
                            },
                            modifier = Modifier.testTag("im_thread_chip_${thread.peerId}"),
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }

        if (activeConfId != null) {
            val activeConf = conferenceSessions[activeConfId]
            if (activeConf != null) {
                val confUnread = unreadConferences[activeConfId] ?: 0
                LaunchedEffect(activeConfId, confUnread) {
                    if (confUnread > 0) {
                        host.session.markConferenceRead(activeConfId)
                    }
                }
                PredictiveBackContentHost(
                    enabled = true,
                    onBack = {
                        openId = null
                        openConferenceId = null
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    ConferenceConversationView(
                        host = host,
                        conference = activeConf,
                        entries = conferenceChat[activeConfId].orEmpty(),
                        mutedIds = mutedIds,
                        knownNames = knownNames,
                        onBack = { openConferenceId = null },
                        onLeave = {
                            host.session.leaveConferenceSession(activeConfId)
                            openConferenceId = null
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                return
            }
        }

        if (id == null) {
            if (threads.isEmpty() && sortedConferences.isEmpty() && conferenceInvites.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LinkpointStateBlock(
                        message = "No messages yet. Open someone from People to start one.",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                return
            }
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier
                        .then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier)
                        .fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(look.listSpacing),
                ) {
                    items(conferenceInvites, key = { "conf_invite_${it.id}" }) { invite ->
                        ConferenceInvitationBanner(
                            invite = invite,
                            onJoin = {
                                host.session.acceptConferenceInvitation(invite)
                                openId = null
                                openConferenceId = invite.sessionId
                            },
                            onDecline = {
                                host.session.declineConferenceInvitation(invite)
                            },
                        )
                    }
                    items(sortedConferences, key = { "conf_${it.sessionId}" }) { conf ->
                        val confLines = conferenceChat[conf.sessionId].orEmpty()
                        val lastLine = confLines.lastOrNull()
                        val unreadCount = unreadConferences[conf.sessionId] ?: 0
                        val participantLabel = pluralStringResource(
                            R.plurals.chat_conference_participant_count,
                            conf.participantIds.size,
                            conf.participantIds.size,
                        )
                        val previewText = lastLine?.let { "${it.fromName}: ${it.text}" }
                            ?: stringResource(R.string.chat_conference_tap_to_open)
                        ThemedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("conference_thread_row_${conf.sessionId}"),
                            onClick = {
                                host.session.markConferenceRead(conf.sessionId)
                                openId = null
                                openConferenceId = conf.sessionId
                            },
                        ) {
                            SafeListItem(
                                containerColor = Color.Transparent,
                                leadingContent = {
                                    Icon(
                                        imageVector = Icons.Filled.Groups,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                },
                                headlineContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = conf.title,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        LinkpointBadge(count = unreadCount)
                                    }
                                },
                                supportingContent = {
                                    Text(
                                        text = "$participantLabel · $previewText",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                    items(threads, key = { it.peerId }) { thread ->
                        val sessionKey = me?.let { app.linkpoint.core.net.Messages.imSessionId(it, thread.peerId) } ?: thread.peerId
                        val threadEntries = ims.filter { it.sessionId == sessionKey }
                        val displayName = resolveImThreadTitle(
                            threadEntries = threadEntries,
                            otherId = thread.peerId,
                            knownNames = knownNames,
                            friends = friends,
                        ).takeUnless { it == "—" } ?: thread.peerName
                        val unreadCount = unreadIms[sessionKey] ?: 0
                        val blocked = thread.peerId in mutedIds
                        ThemedCard(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                host.session.markImSessionRead(sessionKey)
                                openId = thread.peerId
                                openName = displayName
                            },
                        ) {
                            SafeListItem(
                                containerColor = Color.Transparent,
                                headlineContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = if (blocked) "$displayName · Blocked" else displayName,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        LinkpointBadge(count = unreadCount)
                                    }
                                },
                                supportingContent = {
                                    Text(
                                        text = thread.preview.ifBlank { "Tap to open conversation" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }
            }
            return
        }

        var text by remember(id) { mutableStateOf("") }
        var imError by remember(id) { mutableStateOf<String?>(null) }
        val sendImMessage: () -> Unit = {
            host.session.setImTyping(id, false)
            if (runConnectedSessionAction(
                    session = host.session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { imError = it },
                ) {
                    host.session.sendInstantMessage(id, text, peerName = openName)
                }
            ) {
                imError = null
                text = ""
            }
        }

        PredictiveBackContentHost(
            enabled = true,
            onBack = {
                openId = null
                openConferenceId = null
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxSize()) {
                val sid = me?.let { app.linkpoint.core.net.Messages.imSessionId(it, id) }
                val sessionUnread = sid?.let { unreadIms[it] } ?: 0
                LaunchedEffect(sid, sessionUnread) {
                    if (sid != null && sessionUnread > 0) {
                        host.session.markImSessionRead(sid)
                    }
                }
                val lines = ims.filter { it.sessionId == sid }
                val peerLures = remember(offers, id, openName) {
                    matchLuresForPeer(offers, id, openName)
                }
                val typingPeers by host.session.typingPeers.collectAsState()
                val peerIsTyping = id in typingPeers
                val blocked = id in mutedIds
                LaunchedEffect(isConnected) {
                    if (isConnected && imError == disconnectedMsg) {
                        imError = null
                    }
                }
                var inputFocused by remember(id) { mutableStateOf(false) }
                LaunchedEffect(id, text, inputFocused) {
                    if (inputFocused && text.isNotBlank()) {
                        host.session.setImTyping(id, true)
                        delay(TYPING_IDLE_TIMEOUT_MS)
                        host.session.setImTyping(id, false)
                    } else {
                        host.session.setImTyping(id, false)
                    }
                }
                DisposableEffect(host, id) {
                    onDispose {
                        host.session.setImTyping(id, false)
                    }
                }
                val imCtx = LocalContext.current
                val imScope = rememberCoroutineScope()
                var imVoiceCallFeedback by remember(id) { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
                val voiceCallFailedMsg = stringResource(R.string.voice_call_start_failed)
                val imMicPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (!granted) host.session.voice.setMicrophoneMuted(true)
                    if (sid != null) {
                        imVoiceCallFeedback = AsyncActionFeedback.Idle
                        imScope.launch {
                            try {
                                host.session.startVoiceCall(
                                    sessionId = sid,
                                    label = openName,
                                    isGroupCall = false,
                                    targetAgentId = id,
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                imVoiceCallFeedback = AsyncActionFeedback.Error(voiceCallFailedMsg)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(
                        onClick = { openId = null },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_action_back_cd))
                    }
                    Text(
                        text = openName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .linkpointHeading(),
                    )
                    if (id != me && sid != null) {
                        IconButton(
                            onClick = {
                                val hasMic = ContextCompat.checkSelfPermission(
                                    imCtx,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasMic) {
                                    imVoiceCallFeedback = AsyncActionFeedback.Idle
                                    imScope.launch {
                                        try {
                                            host.session.startVoiceCall(
                                                sessionId = sid,
                                                label = openName,
                                                isGroupCall = false,
                                                targetAgentId = id,
                                            )
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            imVoiceCallFeedback = AsyncActionFeedback.Error(voiceCallFailedMsg)
                                        }
                                    }
                                } else {
                                    imMicPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("im_voice_call_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Call,
                                contentDescription = stringResource(R.string.social_voice_start_call_cd, openName),
                            )
                        }
                    }
                    IconButton(
                        onClick = { host.openProfile(id, openName) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("im_open_profile_button"),
                    ) {
                        Icon(Icons.Filled.Person, contentDescription = stringResource(R.string.chat_open_profile_cd))
                    }
                    if (id != me) {
                        ThemedButton(
                            enabled = isConnected,
                            onClick = {
                                val _ = runConnectedSessionAction(
                                    session = host.session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { imError = it },
                                ) {
                                    if (blocked) {
                                        host.session.unmuteEntity(id, openName)
                                    } else {
                                        host.session.muteEntity(id, openName, isObject = false)
                                    }
                                }
                            },
                            variant = ThemedButtonVariant.TEXT,
                        ) {
                            Text(
                                text = if (blocked) stringResource(R.string.chat_action_unblock) else stringResource(R.string.chat_action_block),
                                color = if (blocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                LinkpointInlineStatusBanner(
                    feedback = imVoiceCallFeedback,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    onDismiss = { imVoiceCallFeedback = AsyncActionFeedback.Idle },
                    testTag = "im_voice_call_feedback_banner",
                )
                val transcriptMessages = remember(lines) { lines.map(ChatEntry::toTranscriptMessage) }
                TranscriptList(
                    messages = transcriptMessages,
                    emptyMessage = "Nothing yet.",
                    clipboardLabel = "Chat Message",
                    rowTestTagPrefix = "chat_message_row_",
                    modifier = Modifier.weight(1f),
                    selfId = me,
                    mutedIds = mutedIds,
                    pendingLures = peerLures,
                    onAcceptLure = { lure ->
                        val _ = runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { imError = it },
                        ) {
                            host.session.acceptOffer(lure)
                        }
                    },
                    onDeclineLure = { lure ->
                        val _ = runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { imError = it },
                        ) {
                            host.session.declineOffer(lure)
                        }
                    },
                    onToggleBlock = { senderId, senderName, isObject, currentlyMuted ->
                        val _ = runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { imError = it },
                        ) {
                            if (currentlyMuted) {
                                host.session.unmuteEntity(senderId, senderName)
                            } else {
                                host.session.muteEntity(senderId, senderName, isObject = isObject)
                            }
                        }
                    },
                    onOpenProfile = { senderId, senderName -> host.openProfile(senderId, senderName) },
                    onTeleportLandmark = { dest ->
                        host.teleportToLocation(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
                    },
                    onViewLandmarkOnMap = host::openLocationOnMap,
                    onSaveLandmark = host::saveLandmarkDestination,
                    onLinkClick = { uri, sender -> host.handleViewerUri(uri, sourceLabel = sender) },
                    resolveAgentName = { host.session.knownName(it) },
                    resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
                    onOpenFullLog = onOpenFullLog,
                )
                if (peerIsTyping) {
                    Text(
                        text = stringResource(R.string.social_chat_is_typing, openName),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("im_typing_indicator"),
                    )
                }
                Composer(
                    text = text,
                    onText = {
                        text = it
                        imError = null
                    },
                    hint = stringResource(R.string.chat_message_hint, openName),
                    errorMessage = imError,
                    onFocusChange = { focused ->
                        inputFocused = focused
                        host.worldInput.textInputFocused = focused
                    },
                    onSend = sendImMessage,
                )
            }
        }
    }
}

/**
 * Pure thread-title resolver for 1-to-1 IM conversations so unreplied outgoing threads
 * display the resolved recipient name instead of the local resident's own name.
 */
internal fun resolveImThreadTitle(
    threadEntries: List<ChatEntry>,
    otherId: UUID?,
    knownNames: Map<UUID, String>,
    friends: List<app.linkpoint.core.model.Friend>,
): String = threadEntries.lastOrNull { !it.outgoing }?.fromName?.takeIf { it.isNotBlank() }
    ?: threadEntries.lastOrNull { !it.peerName.isNullOrBlank() }?.peerName
    ?: otherId?.let { knownNames[it] }?.takeIf { it.isNotBlank() }
    ?: otherId?.let { id -> friends.firstOrNull { it.id == id }?.name }?.takeIf { it.isNotBlank() }
    ?: "—"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConferenceInvitationBanner(
    invite: PendingOffer.ConferenceInvitation,
    onJoin: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ThemedToolPanel(
        title = invite.sessionName.ifBlank { stringResource(R.string.chat_conference_invite_title) },
        subtitle = stringResource(R.string.chat_conference_invite_from, invite.fromName.ifBlank { "—" }),
        modifier = modifier
            .fillMaxWidth()
            .testTag("conference_invite_banner_${invite.sessionId}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (invite.text.isNotBlank()) {
                Text(
                    text = invite.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onJoin,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("conference_invite_join_${invite.sessionId}"),
                ) {
                    Text(stringResource(R.string.chat_conference_join))
                }
                ThemedButton(
                    onClick = onDecline,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("conference_invite_decline_${invite.sessionId}"),
                ) {
                    Text(stringResource(R.string.chat_conference_decline))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConferenceConversationView(
    host: ViewerHost,
    conference: ConferenceSession,
    entries: List<ConferenceChatEntry>,
    mutedIds: Set<UUID>,
    knownNames: Map<UUID, String>,
    onBack: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember(conference.sessionId) { mutableStateOf("") }
    var showRoster by rememberSaveable(conference.sessionId) { mutableStateOf(false) }
    val visibleEntries = remember(entries, mutedIds) {
        entries.filter { e -> e.fromId == null || e.fromId !in mutedIds }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(visibleEntries.size) {
        if (visibleEntries.isNotEmpty()) {
            listState.animateScrollToItem(visibleEntries.lastIndex)
        }
    }

    Column(modifier = modifier.testTag("conference_session_view")) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_action_back_cd))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = conference.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.chat_conference_participant_count,
                            conference.participantIds.size,
                            conference.participantIds.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.chat_conference_roster),
                    icon = Icons.Filled.Groups,
                    checked = showRoster,
                    onClick = { showRoster = true },
                    modifier = Modifier.testTag("conference_roster_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.chat_conference_leave),
                    icon = Icons.AutoMirrored.Filled.ExitToApp,
                    accent = MaterialTheme.colorScheme.error,
                    onClick = onLeave,
                    modifier = Modifier.testTag("conference_leave_button"),
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (visibleEntries.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LinkpointStateBlock(
                    message = stringResource(R.string.chat_conference_empty_transcript),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visibleEntries, key = { it.id }) { line ->
                    val ts = remember(line.timestampMs) {
                        chatTimeFmt.format(Instant.ofEpochMilli(line.timestampMs).atZone(ZoneId.systemDefault()))
                    }
                    ThemedCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = if (line.outgoing) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                        } else {
                            null
                        },
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = line.fromName,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = ts,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Text(
                                text = line.text,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }

        Composer(
            text = text,
            onText = { text = it },
            hint = stringResource(R.string.chat_message_hint, conference.title),
            onFocusChange = { host.worldInput.textInputFocused = it },
        ) {
            host.session.sendConferenceChat(conference.sessionId, text)
            text = ""
        }
    }

    if (showRoster) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val participants = remember(conference.participantIds, conference.participantNames, knownNames) {
            conference.participantIds
                .map { pid ->
                    val resolved = conference.participantNames[pid]?.takeIf { it.isNotBlank() && it != "—" }
                        ?: knownNames[pid]?.takeIf { it.isNotBlank() }
                        ?: "—"
                    pid to resolved
                }
                .sortedBy { it.second.lowercase(Locale.ROOT) }
        }
        ThemedBottomSheet(
            onDismissRequest = { showRoster = false },
            sheetState = sheetState,
            title = stringResource(R.string.chat_conference_roster_title),
            subtitle = pluralStringResource(
                R.plurals.chat_conference_participant_count,
                participants.size,
                participants.size,
            ),
            onClose = { showRoster = false },
            modifier = Modifier.testTag("conference_roster_sheet"),
        ) {
            if (participants.isEmpty()) {
                Text(
                    text = stringResource(R.string.chat_conference_roster_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(participants, key = { it.first }) { (pid, pname) ->
                        SafeListItem(
                            containerColor = Color.Transparent,
                            leadingContent = {
                                Icon(Icons.Filled.Person, contentDescription = null)
                            },
                            headlineContent = {
                                Text(
                                    text = pname,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier
                                .clickable(role = Role.Button) {
                                    showRoster = false
                                    host.openProfile(pid, pname)
                                }
                                .testTag("conference_roster_member_$pid"),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Dedicated group chat sessions tab (`Local` / `Messages` / `Groups`).
 * Starts group sessions lazily on demand when a group conversation is opened, keeps group
 * messages separate from direct 1-to-1 resident IMs, and exposes the session's group notices
 * and active participant roster.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupsChat(
    host: ViewerHost,
    groupTarget: Pair<UUID, String>?,
    isConnected: Boolean,
    clearNotificationOnOpen: Boolean = true,
    onOpenFullLog: (() -> Unit)? = null,
) {
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val groups by host.session.groups.collectAsState()
    val groupChat by host.session.groupChat.collectAsState()
    val activeSessions by host.session.activeGroupSessions.collectAsState()
    val groupNotices by host.session.groupNotices.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val contacts by host.contacts.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val groupNoticeTarget by host.groupNoticeTarget.collectAsState()
    val unreadGroups = chatUnread.groupCounts
    val unreadGroupNotices by host.session.unreadGroupNoticeCounts.collectAsState()

    val groupCoalescer = remember { ChatAnnouncementCoalescer() }
    var groupLiveAnnouncement by remember { mutableStateOf("") }
    var groupPendingVersion by remember { mutableIntStateOf(0) }
    val groupNames = remember(groups) { groups.associate { it.id to it.name } }
    val allGroupEntries = remember(groupChat) {
        groupChat.values.flatten().sortedBy { it.id }
    }

    LaunchedEffect(allGroupEntries, groupNames, mutedIds) {
        if (groupCoalescer.ingestGroupChat(allGroupEntries, groupNames, mutedIds)) {
            val now = System.currentTimeMillis()
            val immediate = groupCoalescer.flush(now)
            if (immediate != null) {
                groupLiveAnnouncement = immediate
            } else {
                groupPendingVersion++
            }
        }
    }

    LaunchedEffect(groupPendingVersion) {
        if (groupCoalescer.hasPending) {
            val waitMs = groupCoalescer.remainingDelayMs(System.currentTimeMillis())
            if (waitMs > 0L) delay(waitMs)
            groupCoalescer.flush(System.currentTimeMillis(), force = true)?.let {
                groupLiveAnnouncement = it
            }
        }
    }

    var openGroupId by remember { mutableStateOf<UUID?>(null) }
    var openGroupName by remember { mutableStateOf("") }

    LaunchedEffect(groupTarget) {
        groupTarget?.let { (gid, gname) ->
            openGroupId = gid
            openGroupName = gname
            host.groupTarget.value = null
        }
    }
    LaunchedEffect(openGroupId, clearNotificationOnOpen) {
        if (clearNotificationOnOpen) {
            openGroupId?.let { host.backgroundNotifications.clearGroupChat(it) }
        }
    }

    val allGroups = remember(groups, groupChat, activeSessions, groupNotices) {
        val byId = LinkedHashMap<UUID, GroupInfo>()
        groups.forEach { byId[it.id] = it }
        (activeSessions + groupChat.keys + groupNotices.map { it.groupId }).forEach { extraId ->
            if (!byId.containsKey(extraId)) {
                val fallbackName = groupNotices.firstOrNull { it.groupId == extraId }?.groupName ?: "—"
                byId[extraId] = GroupInfo(extraId, fallbackName, acceptNotices = true)
            }
        }
        byId.values.toList()
    }

    val gid = openGroupId
    val look = LocalLinkpointLook.current

    Column(Modifier.fillMaxSize()) {
        if (groupLiveAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(groupLiveAnnouncement)
                    .testTag("group_chat_live_region"),
            )
        }
        if (look.look.chips && allGroups.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("group_thread_switcher_strip"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (g in allGroups) {
                        val isActive = gid == g.id
                        ThemedHudChip(
                            label = g.name.ifBlank { "—" },
                            icon = if (g.id in activeSessions) Icons.Filled.Groups else null,
                            selected = isActive,
                            role = Role.Tab,
                            onClick = {
                                openGroupId = g.id
                                openGroupName = g.name
                            },
                            modifier = Modifier.testTag("group_thread_chip_${g.id}"),
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }

        if (gid == null) {
            if (allGroups.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LinkpointStateBlock(
                        message = stringResource(R.string.chat_group_empty),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                return
            }

            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier
                        .then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier)
                        .fillMaxSize()
                        .testTag("group_conversations_list"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(look.listSpacing),
                ) {
                    items(allGroups, key = { it.id }) { g ->
                        val messages = groupChat[g.id].orEmpty()
                        val last = messages.lastOrNull()
                        val isActive = g.id in activeSessions
                        val noticeCount = groupNotices.count { it.groupId == g.id }
                        val groupUnread = (unreadGroups[g.id] ?: 0) + (unreadGroupNotices[g.id] ?: 0)
                        val preview = when {
                            last != null -> "${last.fromName}: ${last.text}"
                            isActive -> stringResource(R.string.chat_group_session_active_preview)
                            else -> stringResource(R.string.chat_group_tap_to_join_preview)
                        }
                        ThemedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("group_chat_item_${g.id}"),
                            onClick = {
                                openGroupId = g.id
                                openGroupName = g.name
                            },
                        ) {
                            SafeListItem(
                                containerColor = Color.Transparent,
                                leadingContent = {
                                    Icon(
                                        Icons.Filled.Groups,
                                        contentDescription = null,
                                        tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                headlineContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = g.name.ifBlank { "—" },
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        LinkpointBadge(count = groupUnread)
                                    }
                                },
                                supportingContent = {
                                    Text(preview, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingContent = if (noticeCount > 0 || isActive) {
                                    {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (noticeCount > 0) {
                                                Surface(
                                                    shape = MaterialTheme.shapes.extraSmall,
                                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                ) {
                                                    Text(
                                                        text = pluralStringResource(R.plurals.chat_group_notice_count, noticeCount, noticeCount),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                            if (isActive) {
                                                Surface(
                                                    shape = MaterialTheme.shapes.extraSmall,
                                                    color = MaterialTheme.colorScheme.primaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.social_chat_live),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
            return
        }

        PredictiveBackContentHost(
            enabled = true,
            onBack = { openGroupId = null },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            var text by remember(gid) { mutableStateOf("") }
            var groupError by remember(gid) { mutableStateOf<String?>(null) }
            val sendGroupMessage: () -> Unit = {
                if (runConnectedSessionAction(
                        session = host.session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { groupError = it },
                    ) {
                        host.session.sendGroupChat(gid, text)
                    }
                ) {
                    groupError = null
                    text = ""
                }
            }
            Column(Modifier.fillMaxSize()) {
                // Lazily start the group session on demand when opened and mark its messages read.
                val currentGroupUnread = unreadGroups[gid] ?: 0
                LaunchedEffect(gid) {
                    host.session.markGroupChatRead(gid)
                }
                LaunchedEffect(gid, isConnected) {
                    if (isConnected) {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.startGroupSession(gid)
                        }
                    }
                }
                LaunchedEffect(gid, currentGroupUnread) {
                    if (currentGroupUnread > 0) {
                        host.session.markGroupChatRead(gid)
                    }
                }

                val resolvedGroupName = groups.firstOrNull { it.id == gid }?.name?.takeIf { it.isNotBlank() }
                    ?: openGroupName.ifBlank { "—" }
                val lines = groupChat[gid].orEmpty()
                val rosterParticipants = remember(lines, friends, nearby, contacts, mutedIds, host.session.selfId) {
                    buildGroupRosterParticipants(
                        lines = lines,
                        friends = friends,
                        nearby = nearby,
                        contacts = contacts,
                        mutedIds = mutedIds,
                        selfId = host.session.selfId,
                    )
                }
                val sessionNotices = remember(groupNotices, gid) { groupNotices.filter { it.groupId == gid } }
                val hasPendingNoticeAttachment = sessionNotices.any {
                    it.hasAttachment && it.attachmentState == NoticeAttachmentState.AVAILABLE
                }
                var showNotices by rememberSaveable(gid) { mutableStateOf(false) }
                var showRoster by rememberSaveable(gid) { mutableStateOf(false) }
                LaunchedEffect(hasPendingNoticeAttachment) {
                    if (hasPendingNoticeAttachment) showNotices = true
                }
                LaunchedEffect(gid, groupNoticeTarget) {
                    if (groupNoticeTarget == gid) {
                        showNotices = true
                        host.groupNoticeTarget.value = null
                    }
                }
                LaunchedEffect(gid, showNotices, sessionNotices.size) {
                    if (showNotices) {
                        host.session.markGroupNoticesRead(gid)
                    }
                }

                LaunchedEffect(isConnected) {
                    if (isConnected && groupError == disconnectedMsg) {
                        groupError = null
                    }
                }
                val groupCtx = LocalContext.current
                val groupScope = rememberCoroutineScope()
                val groupMicPermLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (!granted) host.session.voice.setMicrophoneMuted(true)
                    groupScope.launch {
                        try {
                            host.session.startVoiceCall(
                                sessionId = gid,
                                label = resolvedGroupName,
                                isGroupCall = true,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        }
                    }
                }

                Column(Modifier.weight(1f).fillMaxWidth().testTag("group_session_view")) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            IconButton(
                                onClick = { openGroupId = null },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_action_back_cd))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = resolvedGroupName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.linkpointHeading(),
                                )
                                Text(
                                    text = if (gid in activeSessions) {
                                        stringResource(R.string.chat_group_session_active)
                                    } else {
                                        stringResource(R.string.chat_group_session_starting)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.linkpointPoliteStatus(),
                                )
                            }
                            IconButton(
                                onClick = {
                                    val hasMic = ContextCompat.checkSelfPermission(
                                        groupCtx,
                                        Manifest.permission.RECORD_AUDIO,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (hasMic) {
                                        groupScope.launch {
                                            try {
                                                host.session.startVoiceCall(
                                                    sessionId = gid,
                                                    label = resolvedGroupName,
                                                    isGroupCall = true,
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                            }
                                        }
                                    } else {
                                        groupMicPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("group_voice_call_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Call,
                                    contentDescription = stringResource(R.string.social_voice_start_call_cd, resolvedGroupName),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedHudChip(
                                label = stringResource(R.string.social_chat_roster),
                                icon = Icons.Filled.Groups,
                                checked = showRoster,
                                onClick = { showRoster = !showRoster },
                                modifier = Modifier.testTag("group_roster_toggle"),
                            )
                            ThemedButton(
                                onClick = { showNotices = !showNotices },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("group_session_notices_toggle"),
                                variant = ThemedButtonVariant.TEXT,
                            ) {
                                Icon(Icons.Filled.Campaign, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = pluralStringResource(R.plurals.chat_group_notices_button, sessionNotices.size, sessionNotices.size),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            if (gid in activeSessions) {
                                ThemedButton(
                                    enabled = isConnected,
                                    onClick = {
                                        if (runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { groupError = it },
                                            ) {
                                                host.session.leaveGroupSession(gid)
                                            }
                                        ) {
                                            openGroupId = null
                                        }
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_session_leave_button"),
                                    variant = ThemedButtonVariant.TEXT,
                                ) {
                                    Text(
                                        text = stringResource(R.string.social_chat_leave),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    if (showNotices) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .testTag("group_session_notice_list"),
                        ) {
                            if (sessionNotices.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.social_chat_no_notices_received_in_during, resolvedGroupName),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp),
                                )
                            } else {
                                LazyColumn(
                                    contentPadding = PaddingValues(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(sessionNotices, key = { it.id }) { notice ->
                                        GroupNoticeCard(notice = notice, host = host, showGroupName = false)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val isWide = maxWidth >= 600.dp
                        val transcriptMessages = remember(lines) { lines.map(GroupChatEntry::toTranscriptMessage) }
                        val transcriptPane: @Composable (Modifier) -> Unit = { mod ->
                            TranscriptList(
                                messages = transcriptMessages,
                                emptyMessage = "Group session joined. Messages sent while you are connected appear here.",
                                clipboardLabel = "Group Message",
                                rowTestTagPrefix = "group_message_row_",
                                modifier = mod,
                                selfId = host.session.selfId,
                                mutedIds = mutedIds,
                                onOpenProfile = { senderId, senderName -> host.openProfile(senderId, senderName) },
                                onToggleBlock = { senderId, senderName, _, currentlyMuted ->
                                    val _ = runConnectedSessionAction(
                                        session = host.session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { groupError = it },
                                    ) {
                                        if (currentlyMuted) {
                                            host.session.unmuteEntity(senderId, senderName)
                                        } else {
                                            host.session.muteEntity(senderId, senderName, isObject = false)
                                        }
                                    }
                                },
                                onTeleportLandmark = { dest ->
                                    host.teleportToLocation(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
                                },
                                onViewLandmarkOnMap = host::openLocationOnMap,
                                onSaveLandmark = host::saveLandmarkDestination,
                                onLinkClick = { uri, sender -> host.handleViewerUri(uri, sourceLabel = sender) },
                                resolveAgentName = { host.session.knownName(it) },
                                resolveGroupName = { id -> host.session.groups.value.firstOrNull { it.id == id }?.name },
                                onOpenFullLog = onOpenFullLog,
                            )
                        }

                        if (isWide && showRoster) {
                            Row(Modifier.fillMaxSize()) {
                                transcriptPane(Modifier.weight(1f).fillMaxHeight())
                                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Box(
                                    modifier = Modifier
                                        .width(280.dp)
                                        .fillMaxHeight()
                                        .padding(8.dp),
                                ) {
                                    GroupRosterPanel(
                                        groupName = resolvedGroupName,
                                        participants = rosterParticipants,
                                        onClose = { showRoster = false },
                                        onOpenProfile = { pid, pname -> host.openProfile(pid, pname) },
                                        onToggleBlock = { pid, pname, isBlocked ->
                                            val _ = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { groupError = it },
                                            ) {
                                                if (isBlocked) {
                                                    host.session.unmuteEntity(pid, pname)
                                                } else {
                                                    host.session.muteEntity(pid, pname, isObject = false)
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        } else {
                            transcriptPane(Modifier.fillMaxSize())
                            if (showRoster) {
                                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                                ThemedBottomSheet(
                                    onDismissRequest = { showRoster = false },
                                    sheetState = sheetState,
                                ) {
                                    GroupRosterPanel(
                                        groupName = resolvedGroupName,
                                        participants = rosterParticipants,
                                        onClose = { showRoster = false },
                                        onOpenProfile = { pid, pname ->
                                            showRoster = false
                                            host.openProfile(pid, pname)
                                        },
                                        onToggleBlock = { pid, pname, isBlocked ->
                                            val _ = runConnectedSessionAction(
                                                session = host.session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { groupError = it },
                                            ) {
                                                if (isBlocked) {
                                                    host.session.unmuteEntity(pid, pname)
                                                } else {
                                                    host.session.muteEntity(pid, pname, isObject = false)
                                                }
                                            }
                                        },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }

                    Composer(
                        text = text,
                        onText = {
                            text = it
                            groupError = null
                        },
                        hint = stringResource(R.string.chat_message_hint, resolvedGroupName),
                        errorMessage = groupError,
                        onFocusChange = { host.worldInput.textInputFocused = it },
                        onSend = sendGroupMessage,
                    )
                }
            }
        }
    }
}

private data class TranscriptMessage(
    val id: Long,
    val timestampMs: Long,
    val outgoing: Boolean,
    val senderHeader: String,
    val bodyText: String,
    val senderId: UUID?,
    val actionSenderName: String,
    val isObject: Boolean,
    val isHistorical: Boolean,
)

private fun ChatEntry.toTranscriptMessage(): TranscriptMessage {
    val senderHeader = AccessibleControlsDefaults.formatChatSenderHeader(this)
    val sanitizedSenderId =
        if (kind == ChatKind.SYSTEM) {
            null
        } else {
            fromId?.takeUnless { it == app.linkpoint.core.net.Messages.NULL_UUID }
        }
    return TranscriptMessage(
        id = id,
        timestampMs = timestampMs,
        outgoing = outgoing,
        senderHeader = senderHeader,
        bodyText = AccessibleControlsDefaults.formatChatBodyText(this),
        senderId = sanitizedSenderId,
        actionSenderName = fromName.ifBlank { senderHeader },
        isObject = kind == ChatKind.OBJECT_IM,
        isHistorical = isHistorical,
    )
}

private fun GroupChatEntry.toTranscriptMessage(): TranscriptMessage {
    val trimmedSender = fromName.trim()
    return TranscriptMessage(
        id = id,
        timestampMs = timestampMs,
        outgoing = outgoing,
        senderHeader = AccessibleControlsDefaults.formatChatSenderHeader(fromName = fromName, outgoing = outgoing),
        bodyText = text,
        senderId = fromId?.takeUnless { it == app.linkpoint.core.net.Messages.NULL_UUID },
        actionSenderName = trimmedSender.ifBlank { if (outgoing) "You" else "Resident" },
        isObject = false,
        isHistorical = isHistorical,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TranscriptList(
    messages: List<TranscriptMessage>,
    emptyMessage: String,
    clipboardLabel: String,
    rowTestTagPrefix: String,
    modifier: Modifier = Modifier,
    selfId: UUID? = null,
    mutedIds: Set<UUID> = emptySet(),
    pendingLures: List<PendingOffer.Lure> = emptyList(),
    onAcceptLure: ((PendingOffer.Lure) -> Unit)? = null,
    onDeclineLure: ((PendingOffer.Lure) -> Unit)? = null,
    onToggleBlock: ((id: UUID, name: String, isObject: Boolean, currentlyMuted: Boolean) -> Unit)? = null,
    onOpenProfile: ((id: UUID, name: String) -> Unit)? = null,
    onTeleportLandmark: ((SlurlDestination) -> Unit)? = null,
    onViewLandmarkOnMap: ((SlurlDestination) -> Unit)? = null,
    onSaveLandmark: ((SlurlDestination) -> Unit)? = null,
    onLinkClick: ((uri: String, sender: String) -> Unit)? = null,
    resolveAgentName: ((UUID) -> String?)? = null,
    resolveGroupName: ((UUID) -> String?)? = null,
    onOpenFullLog: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val state = rememberLazyListState()
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var actionTarget by remember { mutableStateOf<ChatMessageActionTarget?>(null) }
    val dividerIndex = remember(messages) { findHistoryDividerIndex(messages.map { it.isHistorical }) }

    val totalItems = messages.size + pendingLures.size
    LaunchedEffect(totalItems, imeOpen) {
        if (totalItems > 0) state.animateScrollToItem(totalItems - 1)
    }

    actionTarget?.let { target ->
        ChatMessageActionSheet(
            target = target,
            onDismiss = { actionTarget = null },
            onOpenProfile = { id, name -> onOpenProfile?.invoke(id, name) },
            onCopyMessage = { body -> copyTextToClipboard(context, clipboardLabel, body) },
            onToggleBlock = { id, name, isObject, currentlyMuted ->
                onToggleBlock?.invoke(id, name, isObject, currentlyMuted)
            },
        )
    }

    if (messages.isEmpty() && pendingLures.isEmpty()) {
        Box(modifier) {
            LinkpointStateBlock(
                message = emptyMessage,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = state,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(messages, key = { _, msg -> msg.id }) { idx, msg ->
            val time =
                Instant.ofEpochMilli(msg.timestampMs)
                    .atZone(ZoneId.systemDefault())
                    .format(chatTimeFmt.withLocale(Locale.getDefault()))
            val senderId = msg.senderId
            val canBlock = onToggleBlock != null && !msg.outgoing && senderId != null && senderId != selfId
            val isMuted = senderId != null && senderId in mutedIds
            val landmarks = remember(msg.bodyText) { extractSlurlDestinations(msg.bodyText) }
            val openActions = {
                actionTarget = ChatMessageActionTarget(
                    senderId = senderId,
                    senderName = msg.actionSenderName,
                    bodyText = msg.bodyText,
                    isOutgoing = msg.outgoing,
                    isObject = msg.isObject,
                    canBlock = canBlock,
                    isMuted = isMuted,
                )
            }
            val bubbleBg = when {
                msg.isHistorical && msg.outgoing -> cs.primaryContainer.copy(alpha = 0.12f)
                msg.isHistorical -> cs.surfaceContainerLow
                msg.outgoing -> cs.primaryContainer.copy(alpha = 0.22f)
                else -> cs.surfaceContainer
            }
            val bubbleBorder = when {
                msg.isHistorical && msg.outgoing -> cs.primary.copy(alpha = 0.24f)
                msg.isHistorical -> cs.outlineVariant.copy(alpha = 0.40f)
                msg.outgoing -> cs.primary.copy(alpha = 0.35f)
                else -> cs.outlineVariant.copy(alpha = 0.45f)
            }
            val senderColor = when {
                msg.isHistorical && msg.outgoing -> cs.primary.copy(alpha = 0.90f)
                msg.isHistorical -> cs.onSurfaceVariant
                msg.outgoing -> cs.primary
                else -> cs.onSurface
            }
            val bodyColor = if (msg.isHistorical) cs.onSurface.copy(alpha = 0.86f) else cs.onSurface

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = if (msg.outgoing) Alignment.End else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (msg.outgoing) Arrangement.End else Arrangement.Start,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .semantics(mergeDescendants = true) {},
                ) {
                    Text(
                        text = msg.senderHeader,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = senderColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "· $time",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = bubbleBg,
                    border = BorderStroke(1.dp, bubbleBorder),
                    modifier = Modifier
                        .then(if (msg.outgoing) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
                        .clip(MaterialTheme.shapes.medium)
                        .combinedClickable(
                            onClick = openActions,
                            onLongClick = openActions,
                        )
                        .testTag("$rowTestTagPrefix${msg.id}"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LinkifiedMessageText(
                            messageId = msg.id,
                            rawText = msg.bodyText,
                            onLinkClick = { uri -> onLinkClick?.invoke(uri, msg.senderHeader) },
                            style = MaterialTheme.typography.bodyMedium,
                            color = bodyColor,
                            resolveAgentName = resolveAgentName,
                            resolveGroupName = resolveGroupName,
                        )
                        for (dest in landmarks) {
                            LandmarkCard(
                                destination = dest,
                                onTeleport = { onTeleportLandmark?.invoke(dest) },
                                onViewOnMap = { onViewLandmarkOnMap?.invoke(dest) },
                                onSave = { onSaveLandmark?.invoke(dest) },
                            )
                        }
                    }
                }
                if (dividerIndex == idx) {
                    PreviousSessionDivider(onOpenFullLog = onOpenFullLog)
                }
            }
        }
        items(pendingLures, key = { "lure_${it.id}" }) { lure ->
            LureCard(
                lure = lure,
                onAccept = { onAcceptLure?.invoke(lure) },
                onDecline = { onDeclineLure?.invoke(lure) },
            )
        }
    }
}

@Composable
private fun PreviousSessionDivider(
    onOpenFullLog: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp)
            .testTag("chat_previous_session_divider"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = cs.outlineVariant,
        )
        Text(
            text = stringResource(R.string.chat_previous_session_divider),
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = cs.outlineVariant,
        )
        if (onOpenFullLog != null) {
            ThemedButton(
                onClick = onOpenFullLog,
                variant = ThemedButtonVariant.TEXT,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.testTag("chat_history_full_log_button"),
            ) {
                Text(
                    text = stringResource(R.string.chat_previous_session_full_log),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
            }
        }
    }
}

@Composable
private fun Composer(
    text: String,
    onText: (String) -> Unit,
    hint: String,
    errorMessage: String? = null,
    onFocusChange: (Boolean) -> Unit = {},
    leadingControl: (@Composable () -> Unit)? = null,
    onSend: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            if (isFocused) onFocusChange(false)
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_composer_bar"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leadingControl?.invoke()
                ThemedTextField(
                    value = text,
                    onValueChange = onText,
                    placeholder = {
                        Text(
                            text = hint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    isError = errorMessage != null,
                    supportingText = errorMessage?.let { msg ->
                        {
                            Text(
                                text = msg,
                                modifier = Modifier
                                    .testTag("chat_composer_error")
                                    .linkpointAssertiveAlert(),
                            )
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (text.isNotBlank()) onSend()
                        },
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged {
                            isFocused = it.isFocused
                            onFocusChange(it.isFocused)
                        }
                        .linkpointFieldError(errorMessage)
                        .testTag("chat_composer_input"),
                    maxLines = 4,
                )
                IconButton(
                    onClick = onSend,
                    enabled = text.isNotBlank(),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("chat_composer_send"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Send")
                }
            }
        }
    }
}
