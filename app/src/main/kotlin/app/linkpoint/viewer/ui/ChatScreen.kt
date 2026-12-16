package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.filled.Translate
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.OutboundChatTarget
import app.linkpoint.core.QueuedChatMessage
import app.linkpoint.core.QueuedChatStatus
import app.linkpoint.core.chat.TranslationExclusionPolicy
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupSessionParticipant
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.isLocalGroupModerator
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.ContactSets
import app.linkpoint.core.tools.ResolvedContactSetInfo
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.KeywordAlertMatcher
import app.linkpoint.viewer.KeywordAlertScope
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MessageTranslationState
import app.linkpoint.viewer.data.GroupChatSilenceState
import app.linkpoint.viewer.data.GroupSilenceDuration
import app.linkpoint.viewer.data.GroupSilenceRule
import app.linkpoint.viewer.data.PersistedGroupSilence
import app.linkpoint.viewer.theme.KeywordAlertStyleResolver
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.ResolvedKeywordAlertStyle
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ChatAnnouncementCoalescer
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.KeywordAlertBadge
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LinkpointBadge
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.TranscriptJumpToBottomPill
import app.linkpoint.viewer.ui.components.TranscriptScrollItem
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberTranscriptAutoScrollState
import app.linkpoint.viewer.voice.AndroidSpeechRecognizerClient
import app.linkpoint.viewer.voice.ChatVoiceDictationController
import app.linkpoint.viewer.voice.DictationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

internal fun shouldShowChatVoiceBar(
    isThreadOpen: Boolean,
    voiceState: VoiceSessionState,
): Boolean = !isThreadOpen ||
    voiceState == VoiceSessionState.CONNECTING ||
    voiceState == VoiceSessionState.CONNECTED ||
    voiceState == VoiceSessionState.FAILED

internal data class ComposerDictationTestHooks(
    val isAvailable: Boolean,
    val controllerFactory: () -> ChatVoiceDictationController,
)

internal val LocalComposerDictationTestHooks =
    staticCompositionLocalOf<ComposerDictationTestHooks?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(host: ViewerHost) {
    val sessionState by host.session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val voiceState by host.session.voice.state.collectAsState()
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
    var activeImThreadName by rememberSaveable { mutableStateOf<String?>(null) }
    var activeGroupThreadName by rememberSaveable { mutableStateOf<String?>(null) }
    var isImOrConferenceThreadOpen by rememberSaveable { mutableStateOf(false) }
    var isGroupThreadOpen by rememberSaveable { mutableStateOf(false) }
    val isThreadOpen = when (activeSubView) {
        "local" -> false
        "im" -> isImOrConferenceThreadOpen || target != null || conferenceTarget != null
        else -> isGroupThreadOpen || groupTarget != null
    }

    DisposableEffect(host) {
        host.setChatScreenVisible(true)
        onDispose { host.setChatScreenVisible(false) }
    }

    LaunchedEffect(target) {
        if (target != null) {
            activeImThreadName = target?.second
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        }
    }
    LaunchedEffect(conferenceTarget) {
        if (conferenceTarget != null) {
            activeImThreadName = conferenceTarget?.second
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        }
    }
    LaunchedEffect(groupTarget) {
        if (groupTarget != null) {
            activeGroupThreadName = groupTarget?.second
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "group")
        }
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
    var showVoiceControlsSheet by rememberSaveable { mutableStateOf(false) }
    val incomingVoiceCall by host.session.incomingVoiceCall.collectAsState()
    val scope = rememberCoroutineScope()
    val micPermRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.VOICE,
    )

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
                        micPermRequester.request(
                            onGranted = {
                                acceptAction()
                            },
                            onDenied = {
                                host.session.voice.setMicrophoneMuted(true)
                                acceptAction()
                            },
                        )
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
            if (!isThreadOpen) {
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
                        if (activeSubView == "local") {
                            val localAuto by host.chatTranslationLocalAuto.collectAsState()
                            val targetLang by host.chatTranslationTargetLanguage.collectAsState()
                            val detectedMap by host.chatTranslationController.conversationDetectedLanguages.collectAsState()
                            AutoTranslateHeaderChip(
                                enabled = localAuto,
                                targetLanguage = targetLang,
                                detectedSourceLanguage = detectedMap[ChatTranslationController.LOCAL_CONVERSATION_ID],
                                onToggle = { host.setChatTranslationLocalAuto(!localAuto) },
                                testTag = "local_chat_auto_translate_chip",
                            )
                        }
                        ThemedHudChip(
                            label = "Logs",
                            icon = Icons.Filled.History,
                            checked = showLogsSheet,
                            onClick = { showLogsSheet = true },
                            modifier = Modifier.testTag("chat_open_logs_chip"),
                        )
                    }
                }
            }
            if (shouldShowChatVoiceBar(isThreadOpen = isThreadOpen, voiceState = voiceState)) {
                ChatVoiceBar(
                    host = host,
                    activeSubView = activeSubView,
                    onOpenControls = { showVoiceControlsSheet = true },
                    activeImName = activeImThreadName,
                    activeGroupName = activeGroupThreadName,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            when (activeSubView) {
                "local" -> {
                    val localLines = remember(chat) {
                        chat.filter {
                            it.kind == ChatKind.LOCAL ||
                                it.kind == ChatKind.OBJECT_IM ||
                                it.kind == ChatKind.SYSTEM
                        }
                    }
                    LocalChat(
                        host = host,
                        lines = localLines,
                        isConnected = isConnected,
                        onOpenFullLog = { showLogsSheet = true },
                    )
                }

                "im" -> {
                    val imLines = remember(chat) { chat.filter { it.kind == ChatKind.IM } }
                    Messages(
                        host = host,
                        ims = imLines,
                        target = target,
                        isConnected = isConnected,
                        conferenceTarget = conferenceTarget,
                        onOpenFullLog = { showLogsSheet = true },
                        onActiveImChanged = { activeImThreadName = it },
                        onThreadOpenChanged = { isImOrConferenceThreadOpen = it },
                    )
                }

                else -> GroupsChat(
                    host = host,
                    groupTarget = groupTarget,
                    isConnected = isConnected,
                    onOpenFullLog = { showLogsSheet = true },
                    onActiveGroupChanged = { activeGroupThreadName = it },
                    onThreadOpenChanged = { isGroupThreadOpen = it },
                    onSendIm = { id, name -> openDirectImThread(host, id, name) },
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
    if (showVoiceControlsSheet) {
        val voiceSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { showVoiceControlsSheet = false },
            sheetState = voiceSheetState,
            modifier = Modifier.testTag("chat_voice_controls_sheet"),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 24.dp),
            ) {
                VoiceControlsSheet(
                    host = host,
                    onClose = { showVoiceControlsSheet = false },
                    embeddedInSheet = true,
                )
            }
        }
    }
    val pendingDownloadPrompt by host.chatTranslationController.pendingDownloadPrompt.collectAsState()
    pendingDownloadPrompt?.let { prompt ->
        ModelDownloadConfirmationDialog(
            prompt = prompt,
            onConfirm = { host.chatTranslationController.confirmPendingModelDownload(allowMetered = true) },
            onDismiss = { host.chatTranslationController.dismissPendingModelDownload() },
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
    onActiveConversationChanged: ((String?) -> Unit)? = null,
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
                    onActiveConversationChanged = onActiveConversationChanged,
                    onSendIm = null,
                )
            } else {
                val imLines = remember(chat) { chat.filter { it.kind == ChatKind.IM } }
                Messages(
                    host = host,
                    ims = imLines,
                    target = targetPair,
                    isConnected = isConnected,
                    clearNotificationOnOpen = false,
                    onActiveConversationChanged = onActiveConversationChanged,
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
    val chatBarCommandLineEnabled by host.chatBarCommandLineEnabled.collectAsState()
    val contactSetState by host.contactSetState.collectAsState()
    val localAuto by host.chatTranslationLocalAuto.collectAsState()
    val targetLang by host.chatTranslationTargetLanguage.collectAsState()
    val translationStates by host.chatTranslationController.messageStates.collectAsState()
    val detectedLanguages by host.chatTranslationController.conversationDetectedLanguages.collectAsState()
    val queuedMessages by host.outboundChatQueue.pendingMessages.collectAsState()
    val localQueued = remember(queuedMessages) {
        queuedMessages.filter { it.target is OutboundChatTarget.LocalChat }
    }
    val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
    val keywordMatcher = remember(keywordAlertConfig, host.session.selfName) {
        KeywordAlertMatcher.compile(keywordAlertConfig, host.session.selfName)
    }
    val keywordAlertStyle = resolveKeywordAlertStyle(keywordAlertConfig.highlightStyle)
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val queueFullMsg = stringResource(R.string.chat_queue_full_error)
    val scope = rememberCoroutineScope()
    val chatDrafts by host.chatDrafts.drafts.collectAsState()
    val text = chatDrafts[ChatDraftKey.Local].orEmpty()
    var range by rememberSaveable { mutableStateOf(LocalChatRange.SAY) }
    var inputFocused by remember { mutableStateOf(false) }
    var slashStatusAnnouncement by remember { mutableStateOf("") }
    var slashErrorAnnouncement by remember { mutableStateOf("") }
    var commandError by remember { mutableStateOf<String?>(null) }
    var replyTranslateEnabled by rememberSaveable { mutableStateOf(false) }
    var replyLanguageCode by rememberSaveable {
        mutableStateOf(detectedLanguages[ChatTranslationController.LOCAL_CONVERSATION_ID] ?: if (targetLang == "es") "en" else "es")
    }
    var showReplyLanguagePicker by rememberSaveable { mutableStateOf(false) }
    val outgoingPreview = rememberOutgoingTranslationPreview(
        host = host,
        enabled = replyTranslateEnabled,
        draftText = text,
        replyLanguageCode = replyLanguageCode,
        isLocalChat = true,
    )
    LaunchedEffect(localAuto, lines, targetLang) {
        if (localAuto) {
            for (entry in lines.takeLast(30)) {
                host.chatTranslationController.autoTranslateIncoming(
                    conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
                    messageId = entry.id,
                    rawText = AccessibleControlsDefaults.formatChatBodyText(entry),
                    isOutgoing = entry.outgoing,
                    isSystemMessage = entry.kind == ChatKind.SYSTEM,
                )
            }
        }
    }
    LaunchedEffect(isConnected) {
        if (isConnected && commandError == disconnectedMsg) {
            commandError = null
        }
    }

    LaunchedEffect(text, inputFocused, chatBarCommandLineEnabled) {
        val shouldType = inputFocused &&
            text.isNotBlank() &&
            !text.trimStart().startsWith("/") &&
            !isViewerChatBarCommandInput(text, chatBarCommandLineEnabled)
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
            onSendIm = { id, name -> openDirectImThread(host, id, name) },
            onTeleportLandmark = { dest ->
                host.teleportToLocation(dest.region, dest.x.toFloat(), dest.y.toFloat(), dest.z.toFloat())
            },
            onViewLandmarkOnMap = host::openLocationOnMap,
            onSaveLandmark = host::saveLandmarkDestination,
            onLinkClick = { uri, sender -> host.handleViewerUri(uri, sourceLabel = sender) },
            resolveAgentName = { host.session.knownName(it) },
            resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
            resolveContactSet = { id, isBlocked -> ContactSets.resolve(contactSetState, id, isBlocked) },
            onOpenFullLog = onOpenFullLog,
            translationStates = translationStates,
            onTranslateMessage = { msgId, body ->
                host.chatTranslationController.translateMessage(
                    messageId = msgId,
                    rawText = body,
                    conversationId = ChatTranslationController.LOCAL_CONVERSATION_ID,
                )
            },
            onToggleOriginal = { msgId -> host.chatTranslationController.toggleShowOriginal(msgId) },
            queuedMessages = localQueued,
            onCancelQueued = { val _ = host.cancelQueuedChatMessage(it) },
            keywordMatcher = keywordMatcher,
            keywordScope = KeywordAlertScope.LOCAL_CHAT,
            keywordHighlightColor = keywordAlertStyle.spanForeground,
            keywordAlertStyle = keywordAlertStyle,
        )
        if (showReplyLanguagePicker) {
            TranslationTargetLanguageSheet(
                selectedCode = replyLanguageCode,
                onSelect = { code ->
                    replyLanguageCode = code
                    showReplyLanguagePicker = false
                },
                onDismiss = { showReplyLanguagePicker = false },
            )
        }
        val cs = MaterialTheme.colorScheme
        val layout = LocalLinkpointLayout.current
        Composer(
            host = host,
            text = text,
            onText = {
                host.chatDrafts.setDraft(ChatDraftKey.Local, it)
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
            dictationKey = ChatDraftKey.Local,
            canAutoSend = isConnected || host.canQueueOutboundChat(),
            onDictationError = { msg ->
                commandError = msg
                slashErrorAnnouncement = msg
            },
            replyTranslateEnabled = replyTranslateEnabled,
            onToggleReplyTranslate = { replyTranslateEnabled = !replyTranslateEnabled },
            previewBanner = if (replyTranslateEnabled) {
                {
                    OutgoingTranslationPreviewStrip(
                        replyLanguageCode = replyLanguageCode,
                        previewState = outgoingPreview,
                        onPickLanguage = { showReplyLanguagePicker = true },
                        onClose = { replyTranslateEnabled = false },
                    )
                }
            } else {
                null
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
        ) { outgoingText ->
            host.session.setLocalChatTyping(false)
            val payload = if (
                replyTranslateEnabled &&
                outgoingText == text &&
                !isViewerChatBarCommandInput(outgoingText, chatBarCommandLineEnabled) &&
                !outgoingPreview.isExcluded &&
                !outgoingPreview.translatedText.isNullOrBlank()
            ) {
                outgoingPreview.translatedText
            } else {
                outgoingText
            }
            if (host.canQueueOutboundChat()) {
                val parsed = parseViewerSlashCommand(
                    raw = payload,
                    range = range,
                    commandLineEnabled = chatBarCommandLineEnabled,
                )
                if (parsed is SlashCommandAction.SendChat && parsed.channel == 0) {
                    val enqueued = host.enqueueLocalChat(
                        text = parsed.message,
                        chatType = parsed.chatType,
                        channel = parsed.channel,
                    )
                    if (enqueued != null) {
                        slashErrorAnnouncement = ""
                        commandError = null
                        host.chatDrafts.clear(ChatDraftKey.Local)
                    } else {
                        slashErrorAnnouncement = queueFullMsg
                        commandError = queueFullMsg
                    }
                    return@Composer
                }
            }
            when (val result = dispatchChatOrSlashCommand(host, payload, range, scope)) {
                SlashCommandDispatchResult.Ignored -> {
                    commandError = validateSlashCommandError(
                        raw = outgoingText,
                        range = range,
                        commandLineEnabled = chatBarCommandLineEnabled,
                    )
                }

                SlashCommandDispatchResult.ChatSent -> {
                    slashErrorAnnouncement = ""
                    commandError = null
                    host.chatDrafts.clear(ChatDraftKey.Local)
                }

                is SlashCommandDispatchResult.Status -> {
                    slashErrorAnnouncement = ""
                    slashStatusAnnouncement = result.message
                    commandError = null
                    host.chatDrafts.clear(ChatDraftKey.Local)
                }

                is SlashCommandDispatchResult.Error -> {
                    slashErrorAnnouncement = result.message
                    commandError = result.message
                    if (result.clearInput) host.chatDrafts.clear(ChatDraftKey.Local)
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
    onActiveImChanged: ((String?) -> Unit)? = null,
    onActiveConversationChanged: ((String?) -> Unit)? = null,
    onThreadOpenChanged: ((Boolean) -> Unit)? = null,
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
    val dismissedImThreads by host.dismissedImThreads.dismissedAtMs.collectAsState()
    var openId by remember { mutableStateOf(target?.first) }
    var openName by remember { mutableStateOf(target?.second.orEmpty()) }
    var openConferenceId by remember { mutableStateOf<UUID?>(null) }
    var showComposeSheet by remember { mutableStateOf(false) }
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
    LaunchedEffect(openId, openName, openConferenceId, conferenceSessions, onActiveImChanged) {
        val label = when {
            openId != null -> openName.takeIf { it.isNotBlank() }
            openConferenceId != null -> conferenceSessions[openConferenceId]?.title?.takeIf { it.isNotBlank() }
            else -> null
        }
        onActiveImChanged?.invoke(label)
    }
    val hasOpenImOrConference = openId != null || openConferenceId != null
    LaunchedEffect(hasOpenImOrConference, onThreadOpenChanged) {
        onThreadOpenChanged?.invoke(hasOpenImOrConference)
    }
    DisposableEffect(onThreadOpenChanged) {
        onDispose {
            onThreadOpenChanged?.invoke(false)
        }
    }
    LaunchedEffect(openId, clearNotificationOnOpen) {
        openId?.let { peerId ->
            host.dismissedImThreads.reopen(peerId)
            if (clearNotificationOnOpen) {
                host.backgroundNotifications.clearPrivateIm(peerId)
            }
        }
    }
    LaunchedEffect(openId, openConferenceId, onActiveConversationChanged) {
        val activeKey = openId?.let { BackgroundNotificationManager.privateImKey(it) }
        onActiveConversationChanged?.invoke(activeKey)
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

    val imsBySession = remember(ims) { ims.groupBy { it.sessionId } }
    val threads = remember(ims, offers, openId, openName, me, dismissedImThreads) {
        buildImThreadSummaries(
            ims = ims,
            offers = offers,
            openPeerId = openId,
            openPeerName = openName,
            selfId = me,
            dismissedAtMs = dismissedImThreads,
        )
    }

    fun openImThread(peerId: UUID, peerName: String) {
        val sessionKey = me?.let { app.linkpoint.core.net.Messages.imSessionId(it, peerId) } ?: peerId
        host.dismissedImThreads.reopen(peerId)
        host.session.markImSessionRead(sessionKey)
        openConferenceId = null
        openId = peerId
        openName = peerName
    }

    fun closeImThread(peerId: UUID) {
        val sessionKey = me?.let { app.linkpoint.core.net.Messages.imSessionId(it, peerId) } ?: peerId
        val latestTimestampMs = imsBySession[sessionKey]?.maxOfOrNull { it.timestampMs }
            ?: threads.firstOrNull { it.peerId == peerId }?.lastTimestampMs?.takeIf { it < Long.MAX_VALUE - 1L }
            ?: Long.MIN_VALUE
        host.dismissedImThreads.dismiss(peerId, latestTimestampMs)
        host.session.markImSessionRead(sessionKey)
        host.backgroundNotifications.clearPrivateIm(peerId)
        host.chatDrafts.clear(ChatDraftKey.Im(peerId))
        if (openId == peerId) {
            openId = null
            openName = ""
        }
    }

    if (showComposeSheet) {
        ImComposeResidentSheet(
            host = host,
            isConnected = isConnected,
            onDismiss = { showComposeSheet = false },
            onSelectResident = { peerId, peerName ->
                showComposeSheet = false
                openImThread(peerId, peerName)
            },
        )
    }

    val id = openId
    val activeConfId = openConferenceId
    val look = LocalLinkpointLook.current

    Column(Modifier.fillMaxSize()) {
        if (look.look.chips && id == null && activeConfId == null && (threads.isNotEmpty() || sortedConferences.isNotEmpty())) {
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
                        ThemedHudChip(
                            label = conf.title,
                            icon = Icons.Filled.Groups,
                            selected = false,
                            role = Role.Tab,
                            onClick = {
                                openId = null
                                openConferenceId = conf.sessionId
                            },
                            modifier = Modifier.testTag("conference_thread_chip_${conf.sessionId}"),
                        )
                    }
                    for (thread in threads) {
                        ThemedHudChip(
                            label = if (thread.hasPendingLure) "${thread.peerName} · TP" else thread.peerName,
                            selected = false,
                            role = Role.Tab,
                            accent = if (thread.hasPendingLure) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            onClick = {
                                openImThread(thread.peerId, thread.peerName)
                            },
                            trailingContent = {
                                ThemedIconButton(
                                    onClick = { closeImThread(thread.peerId) },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("im_thread_close_chip_${thread.peerId}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.chat_im_close_thread_cd, thread.peerName),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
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
                            host.chatDrafts.clear(ChatDraftKey.Conference(activeConfId))
                            openConferenceId = null
                        },
                        onOpenFullLog = onOpenFullLog,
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
                        message = stringResource(R.string.chat_im_empty_message),
                        actionLabel = stringResource(R.string.chat_im_new_message),
                        onAction = { showComposeSheet = true },
                        secondaryActionLabel = stringResource(R.string.tab_people),
                        onSecondaryAction = { host.requestAppNavigation(tab = "PEOPLE") },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("im_empty_state"),
                    )
                }
                return
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.chat_im_inbox_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.linkpointHeading(),
                    )
                    val newMessageCd = stringResource(R.string.chat_im_new_message_cd)
                    ThemedButton(
                        onClick = { showComposeSheet = true },
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = newMessageCd }
                            .testTag("im_inbox_new_message_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.chat_im_new_message),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier)
                        .weight(1f)
                        .fillMaxWidth(),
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
                        val threadEntries = imsBySession[sessionKey].orEmpty()
                        val displayName = resolveImThreadTitle(
                            threadEntries = threadEntries,
                            otherId = thread.peerId,
                            knownNames = knownNames,
                            friends = friends,
                        ).takeUnless { it == "—" } ?: thread.peerName
                        val unreadCount = unreadIms[sessionKey] ?: 0
                        val blocked = thread.peerId in mutedIds
                        ThemedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("im_thread_row_${thread.peerId}"),
                            onClick = {
                                openImThread(thread.peerId, displayName)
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
                                trailingContent = {
                                    ThemedIconButton(
                                        onClick = { closeImThread(thread.peerId) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("im_thread_close_row_${thread.peerId}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.chat_im_close_thread_cd, displayName),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
            return
        }

        val chatDrafts by host.chatDrafts.drafts.collectAsState()
        val imDraftKey = ChatDraftKey.Im(id)
        val text = chatDrafts[imDraftKey].orEmpty()
        var imError by remember(id) { mutableStateOf<String?>(null) }
        val queueFullMsg = stringResource(R.string.chat_queue_full_error)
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
                val lines = imsBySession[sid].orEmpty()
                val peerLures = remember(offers, id, openName) {
                    matchLuresForPeer(offers, id, openName)
                }
                val typingPeers by host.session.typingPeers.collectAsState()
                val peerIsTyping = id in typingPeers
                val blocked = id in mutedIds
                val imConversationId = ChatTranslationController.imConversationId(id.toString())
                val autoThreadIds by host.chatTranslationAutoThreadIds.collectAsState()
                val imAutoTranslate = imConversationId in autoThreadIds
                val targetLang by host.chatTranslationTargetLanguage.collectAsState()
                val translationStates by host.chatTranslationController.messageStates.collectAsState()
                val detectedLanguages by host.chatTranslationController.conversationDetectedLanguages.collectAsState()
                val detectedSourceLang = detectedLanguages[imConversationId]
                var replyTranslateEnabled by rememberSaveable(id) { mutableStateOf(false) }
                var replyLanguageCode by rememberSaveable(id) {
                    mutableStateOf(detectedSourceLang ?: if (targetLang == "es") "en" else "es")
                }
                var showReplyLanguagePicker by rememberSaveable(id) { mutableStateOf(false) }
                LaunchedEffect(detectedSourceLang) {
                    if (!replyTranslateEnabled && !detectedSourceLang.isNullOrBlank() && detectedSourceLang != targetLang) {
                        replyLanguageCode = detectedSourceLang
                    }
                }
                val outgoingPreview = rememberOutgoingTranslationPreview(
                    host = host,
                    enabled = replyTranslateEnabled,
                    draftText = text,
                    replyLanguageCode = replyLanguageCode,
                    isLocalChat = false,
                )
                LaunchedEffect(imAutoTranslate, lines, targetLang, imConversationId) {
                    if (imAutoTranslate) {
                        for (entry in lines.takeLast(30)) {
                            host.chatTranslationController.autoTranslateIncoming(
                                conversationId = imConversationId,
                                messageId = entry.id,
                                rawText = AccessibleControlsDefaults.formatChatBodyText(entry),
                                isOutgoing = entry.outgoing,
                                isSystemMessage = entry.kind == ChatKind.SYSTEM,
                            )
                        }
                    }
                }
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
                val imScope = rememberCoroutineScope()
                var imVoiceCallFeedback by remember(id) { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
                var imShareFeedback by remember(id) { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
                val shareFeedbackEvent by host.inventoryShareFeedback.collectAsState()
                var lastShareFeedbackSeq by remember(id) { mutableLongStateOf(shareFeedbackEvent?.seq ?: 0L) }
                LaunchedEffect(shareFeedbackEvent, id) {
                    val fb = shareFeedbackEvent
                    if (fb != null && fb.recipientId == id && fb.seq > lastShareFeedbackSeq) {
                        lastShareFeedbackSeq = fb.seq
                        imShareFeedback = if (fb.isError) {
                            AsyncActionFeedback.Error(fb.message)
                        } else {
                            AsyncActionFeedback.Success(fb.message)
                        }
                    }
                }
                val voiceCallFailedMsg = stringResource(R.string.voice_call_start_failed)
                val imMicPermRequester = rememberMicrophonePermissionRequester(
                    host = host,
                    reason = MicrophonePermissionReason.VOICE,
                )
                fun startImVoiceCall() {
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

                var showImOverflowMenu by remember(id) { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ThemedIconButton(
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
                        ThemedIconButton(
                            onClick = {
                                imMicPermRequester.request(
                                    onGranted = { startImVoiceCall() },
                                    onDenied = {
                                        host.session.voice.setMicrophoneMuted(true)
                                        startImVoiceCall()
                                    },
                                )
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
                    ThemedIconButton(
                        onClick = { host.openProfile(id, openName) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("im_open_profile_button"),
                    ) {
                        Icon(Icons.Filled.Person, contentDescription = stringResource(R.string.chat_open_profile_cd))
                    }
                    Box {
                        ThemedIconButton(
                            onClick = { showImOverflowMenu = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("im_header_more_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.tab_more),
                            )
                        }
                        DropdownMenu(
                            expanded = showImOverflowMenu,
                            onDismissRequest = { showImOverflowMenu = false },
                            modifier = Modifier.testTag("im_header_more_menu"),
                        ) {
                            val autoTranslateLabel = if (imAutoTranslate && !detectedSourceLang.isNullOrBlank() && detectedSourceLang != targetLang) {
                                stringResource(
                                    R.string.social_chat_auto_translate_pair,
                                    detectedSourceLang.uppercase(Locale.ROOT),
                                    targetLang.uppercase(Locale.ROOT),
                                )
                            } else if (imAutoTranslate) {
                                stringResource(
                                    R.string.social_chat_auto_translate_target,
                                    targetLang.uppercase(Locale.ROOT),
                                )
                            } else {
                                stringResource(R.string.social_chat_auto_translate_chip)
                            }
                            ThemedDropdownMenuItem(
                                text = { Text(autoTranslateLabel) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Translate,
                                        contentDescription = null,
                                    )
                                },
                                trailingIcon = if (imAutoTranslate) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    showImOverflowMenu = false
                                    host.toggleChatTranslationThreadAuto(imConversationId)
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("im_auto_translate_chip"),
                            )
                            if (onOpenFullLog != null) {
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_presence_and_logs_chat_im_logs)) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.History,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showImOverflowMenu = false
                                        onOpenFullLog()
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("im_overflow_logs_item"),
                                )
                            }
                            ThemedDropdownMenuItem(
                                text = { Text(stringResource(R.string.chat_im_close_thread_cd, openName)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showImOverflowMenu = false
                                    closeImThread(id)
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("im_header_close_button"),
                            )
                            if (id != me) {
                                ThemedDropdownMenuItem(
                                    enabled = isConnected,
                                    text = {
                                        Text(
                                            text = if (blocked) stringResource(R.string.chat_action_unblock) else stringResource(R.string.chat_action_block),
                                            color = if (blocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = {
                                        showImOverflowMenu = false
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
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("im_overflow_block_item"),
                                )
                            }
                        }
                    }
                }
                LinkpointInlineStatusBanner(
                    feedback = imVoiceCallFeedback,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    onDismiss = { imVoiceCallFeedback = AsyncActionFeedback.Idle },
                    testTag = "im_voice_call_feedback_banner",
                )
                LinkpointInlineStatusBanner(
                    feedback = imShareFeedback,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    onDismiss = { imShareFeedback = AsyncActionFeedback.Idle },
                    testTag = "im_share_feedback_banner",
                )
                val queuedMessages by host.outboundChatQueue.pendingMessages.collectAsState()
                val peerQueued = remember(queuedMessages, id) {
                    queuedMessages.filter { (it.target as? OutboundChatTarget.PrivateIm)?.peerId == id }
                }
                val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
                val keywordMatcher = remember(keywordAlertConfig, host.session.selfName) {
                    KeywordAlertMatcher.compile(keywordAlertConfig, host.session.selfName)
                }
                val keywordAlertStyle = resolveKeywordAlertStyle(keywordAlertConfig.highlightStyle)
                val transcriptMessages = remember(lines) { lines.map(ChatEntry::toTranscriptMessage) }
                TranscriptList(
                    messages = transcriptMessages,
                    emptyMessage = "Nothing yet.",
                    clipboardLabel = "Chat Message",
                    rowTestTagPrefix = "chat_message_row_",
                    modifier = Modifier.weight(1f),
                    conversationKey = id,
                    selfId = me,
                    mutedIds = mutedIds,
                    pendingLures = peerLures,
                    queuedMessages = peerQueued,
                    onCancelQueued = { val _ = host.cancelQueuedChatMessage(it) },
                    keywordMatcher = keywordMatcher,
                    keywordScope = KeywordAlertScope.PRIVATE_IM,
                    keywordHighlightColor = keywordAlertStyle.spanForeground,
                    keywordAlertStyle = keywordAlertStyle,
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
                    resolveContactSet = { id, isBlocked -> host.resolveContactSet(id, isBlocked) },
                    onLinkClick = { uri, sender -> host.handleViewerUri(uri, sourceLabel = sender) },
                    resolveAgentName = { host.session.knownName(it) },
                    resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
                    onOpenFullLog = onOpenFullLog,
                    translationStates = translationStates,
                    onTranslateMessage = { msgId, body ->
                        host.chatTranslationController.translateMessage(
                            messageId = msgId,
                            rawText = body,
                            conversationId = imConversationId,
                        )
                    },
                    onToggleOriginal = { msgId -> host.chatTranslationController.toggleShowOriginal(msgId) },
                )
                if (showReplyLanguagePicker) {
                    TranslationTargetLanguageSheet(
                        selectedCode = replyLanguageCode,
                        onSelect = { code ->
                            replyLanguageCode = code
                            showReplyLanguagePicker = false
                        },
                        onDismiss = { showReplyLanguagePicker = false },
                    )
                }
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
                    host = host,
                    text = text,
                    onText = {
                        host.chatDrafts.setDraft(imDraftKey, it)
                        imError = null
                    },
                    hint = stringResource(R.string.chat_message_hint, openName),
                    errorMessage = imError,
                    onFocusChange = { focused ->
                        inputFocused = focused
                        host.worldInput.textInputFocused = focused
                    },
                    dictationKey = imDraftKey,
                    canAutoSend = isConnected || host.canQueueOutboundChat(),
                    onDictationError = { imError = it },
                    leadingControl = if (id != me && id != Messages.NULL_UUID) {
                        {
                            ThemedIconButton(
                                enabled = isConnected,
                                onClick = { host.openInventorySharePicker(id, openName) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("im_share_inventory_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = stringResource(
                                        R.string.inventory_share_picker_open_cd,
                                        openName,
                                    ),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    replyTranslateEnabled = replyTranslateEnabled,
                    onToggleReplyTranslate = { replyTranslateEnabled = !replyTranslateEnabled },
                    previewBanner = if (replyTranslateEnabled) {
                        {
                            OutgoingTranslationPreviewStrip(
                                replyLanguageCode = replyLanguageCode,
                                previewState = outgoingPreview,
                                onPickLanguage = { showReplyLanguagePicker = true },
                                onClose = { replyTranslateEnabled = false },
                            )
                        }
                    } else {
                        null
                    },
                ) { outgoingText ->
                    host.session.setImTyping(id, false)
                    val payload = if (
                        replyTranslateEnabled &&
                        outgoingText == text &&
                        !outgoingPreview.isExcluded &&
                        !outgoingPreview.translatedText.isNullOrBlank()
                    ) {
                        outgoingPreview.translatedText
                    } else {
                        outgoingText
                    }
                    if (host.canQueueOutboundChat()) {
                        val enqueued = host.enqueuePrivateIm(peerId = id, text = payload, peerName = openName)
                        if (enqueued != null) {
                            imError = null
                            host.chatDrafts.clear(imDraftKey)
                        } else {
                            imError = queueFullMsg
                        }
                    } else if (runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { imError = it },
                        ) {
                            host.session.sendInstantMessage(id, payload, peerName = openName)
                        }
                    ) {
                        imError = null
                        host.chatDrafts.clear(imDraftKey)
                    }
                }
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
internal fun ConferenceConversationView(
    host: ViewerHost,
    conference: ConferenceSession,
    entries: List<ConferenceChatEntry>,
    mutedIds: Set<UUID>,
    knownNames: Map<UUID, String>,
    onBack: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenFullLog: (() -> Unit)? = null,
) {
    val chatDrafts by host.chatDrafts.drafts.collectAsState()
    val conferenceDraftKey = ChatDraftKey.Conference(conference.sessionId)
    val text = chatDrafts[conferenceDraftKey].orEmpty()
    var showRoster by rememberSaveable(conference.sessionId) { mutableStateOf(false) }
    val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
    val keywordMatcher = remember(keywordAlertConfig, host.session.selfName) {
        KeywordAlertMatcher.compile(keywordAlertConfig, host.session.selfName)
    }
    val look = LocalLinkpointLook.current
    val keywordAlertStyle = resolveKeywordAlertStyle(
        style = keywordAlertConfig.highlightStyle,
        baseSurface = look.cardSurface,
    )
    val keywordAlertStateA11y = stringResource(R.string.chat_keyword_alert_state_a11y)
    val visibleEntries = remember(entries, mutedIds) {
        entries.filter { e -> e.fromId == null || e.fromId !in mutedIds }
    }
    val listState = rememberLazyListState()
    val scrollItems = remember(visibleEntries) {
        visibleEntries.map { TranscriptScrollItem(id = it.id, isOutgoing = it.outgoing) }
    }
    val autoScroll = rememberTranscriptAutoScrollState(
        listState = listState,
        items = scrollItems,
        conversationKey = conference.sessionId,
    )

    var showConferenceOverflowMenu by remember(conference.sessionId) { mutableStateOf(false) }
    var conferenceError by remember(conference.sessionId) { mutableStateOf<String?>(null) }

    Column(modifier = modifier.testTag("conference_session_view")) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ThemedIconButton(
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
            Box {
                ThemedIconButton(
                    onClick = { showConferenceOverflowMenu = true },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("conference_header_more_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.tab_more),
                    )
                }
                DropdownMenu(
                    expanded = showConferenceOverflowMenu,
                    onDismissRequest = { showConferenceOverflowMenu = false },
                    modifier = Modifier.testTag("conference_header_more_menu"),
                ) {
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_conference_roster)) },
                        leadingIcon = {
                            Icon(Icons.Filled.Groups, contentDescription = null)
                        },
                        onClick = {
                            showConferenceOverflowMenu = false
                            showRoster = true
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("conference_roster_button"),
                    )
                    if (onOpenFullLog != null) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.social_presence_and_logs_chat_im_logs)) },
                            leadingIcon = {
                                Icon(Icons.Filled.History, contentDescription = null)
                            },
                            onClick = {
                                showConferenceOverflowMenu = false
                                onOpenFullLog()
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("conference_overflow_logs_item"),
                        )
                    }
                    ThemedDropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.chat_conference_leave),
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            showConferenceOverflowMenu = false
                            onLeave()
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("conference_leave_button"),
                    )
                }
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
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visibleEntries, key = { it.id }) { line ->
                        val locale = Locale.getDefault()
                        val ts = remember(line.timestampMs, locale) {
                            LocaleFormatters.formatLocalizedShortTime(line.timestampMs, locale = locale)
                        }
                        val confContactSetState by host.contactSetState.collectAsState()
                        val confMutedIds by host.session.mutedIds.collectAsState()
                        val lineSenderId = line.fromId
                        val lineIsMuted = lineSenderId != null && lineSenderId in confMutedIds
                        val resolvedSenderSet = if (!line.outgoing && lineSenderId != null) {
                            ContactSets.resolve(confContactSetState, lineSenderId, isBlocked = lineIsMuted)
                        } else {
                            null
                        }
                        val senderLabel = resolvedSenderSet?.displayName(line.fromName) ?: line.fromName
                        val senderTint = if (!lineIsMuted && resolvedSenderSet?.colorArgb != null) {
                            Color(resolvedSenderSet.colorArgb!!)
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        val isKeywordMatch = remember(line.id, line.text, line.outgoing, keywordMatcher) {
                            !line.outgoing && keywordMatcher.matches(line.text, KeywordAlertScope.PRIVATE_IM)
                        }
                        ThemedCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    if (isKeywordMatch) {
                                        stateDescription = keywordAlertStateA11y
                                    }
                                }
                                .testTag("conference_message_row_${line.id}"),
                            containerColor = when {
                                isKeywordMatch -> keywordAlertStyle.bubbleSurface
                                line.outgoing -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                else -> null
                            },
                            border = if (isKeywordMatch) BorderStroke(1.dp, keywordAlertStyle.bubbleBorder) else null,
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
                                        text = senderLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = senderTint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    val primarySet = resolvedSenderSet?.primarySet
                                    if (!lineIsMuted && primarySet != null) {
                                        ContactSetBadge(
                                            set = primarySet,
                                            modifier = Modifier.testTag("conference_set_badge_${line.id}"),
                                        )
                                    }
                                    if (isKeywordMatch) {
                                        KeywordAlertBadge(
                                            style = keywordAlertStyle,
                                            modifier = Modifier.testTag("conference_keyword_alert_badge_${line.id}"),
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        text = ts,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                LinkifiedMessageText(
                                    messageId = line.id,
                                    rawText = line.text,
                                    onLinkClick = { uri -> host.handleViewerUri(uri, sourceLabel = line.fromName) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isKeywordMatch) keywordAlertStyle.bodyText else MaterialTheme.colorScheme.onSurface,
                                    resolveAgentName = { host.session.knownName(it) },
                                    resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
                                    keywordMatcher = if (!line.outgoing) keywordMatcher else null,
                                    keywordScope = KeywordAlertScope.PRIVATE_IM,
                                    keywordHighlightColor = keywordAlertStyle.spanForeground,
                                    keywordAlertStyle = keywordAlertStyle,
                                )
                            }
                        }
                    }
                }
                TranscriptJumpToBottomPill(
                    visible = autoScroll.showJumpPill,
                    unreadBelowCount = autoScroll.unreadBelowCount,
                    onClick = autoScroll.jumpToBottom,
                    testTag = "conference_jump_to_bottom_pill",
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 12.dp),
                )
            }
        }

        Composer(
            host = host,
            text = text,
            onText = {
                host.chatDrafts.setDraft(conferenceDraftKey, it)
                conferenceError = null
            },
            hint = stringResource(R.string.chat_message_hint, conference.title),
            errorMessage = conferenceError,
            onFocusChange = { host.worldInput.textInputFocused = it },
            dictationKey = conferenceDraftKey,
            canAutoSend = true,
            onDictationError = { conferenceError = it },
        ) { outgoingText ->
            host.session.sendConferenceChat(conference.sessionId, outgoingText)
            host.chatDrafts.clear(conferenceDraftKey)
            conferenceError = null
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
    onActiveGroupChanged: ((String?) -> Unit)? = null,
    onActiveConversationChanged: ((String?) -> Unit)? = null,
    onThreadOpenChanged: ((Boolean) -> Unit)? = null,
    onSendIm: ((id: UUID, name: String) -> Unit)? = null,
) {
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val groups by host.session.groups.collectAsState()
    val groupChat by host.session.groupChat.collectAsState()
    val activeSessions by host.session.activeGroupSessions.collectAsState()
    val groupNotices by host.session.groupNotices.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val groupNoticeTarget by host.groupNoticeTarget.collectAsState()
    val unreadGroups = chatUnread.groupCounts
    val unreadGroupNotices by host.session.unreadGroupNoticeCounts.collectAsState()
    val groupSilenceState by host.groupChatSilence.collectAsState()
    var silenceClockMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(groupSilenceState) {
        while (true) {
            val now = System.currentTimeMillis()
            silenceClockMs = now
            val nextExpiry = groupSilenceState.persisted.values
                .filterIsInstance<PersistedGroupSilence.SnoozedUntil>()
                .map { it.expiresAtMs }
                .filter { it > now }
                .minOrNull()
                ?: break
            val waitMs = minOf(nextExpiry - now + 50L, 30_000L).coerceAtLeast(1_000L)
            delay(waitMs)
        }
    }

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

    var openGroupId by remember { mutableStateOf(groupTarget?.first) }
    var openGroupName by remember { mutableStateOf(groupTarget?.second.orEmpty()) }

    LaunchedEffect(groupTarget) {
        groupTarget?.let { (gid, gname) ->
            openGroupId = gid
            openGroupName = gname
            host.groupTarget.value = null
        }
    }
    LaunchedEffect(openGroupId, openGroupName) {
        val label = if (openGroupId != null) openGroupName.takeIf { it.isNotBlank() } else null
        onActiveGroupChanged?.invoke(label)
    }
    LaunchedEffect(openGroupId, clearNotificationOnOpen) {
        if (clearNotificationOnOpen) {
            openGroupId?.let { host.backgroundNotifications.clearGroupChat(it) }
        }
    }
    LaunchedEffect(openGroupId, onActiveConversationChanged) {
        val activeKey = openGroupId?.let { BackgroundNotificationManager.groupChatKey(it) }
        onActiveConversationChanged?.invoke(activeKey)
    }
    val hasOpenGroup = openGroupId != null
    LaunchedEffect(hasOpenGroup, onThreadOpenChanged) {
        onThreadOpenChanged?.invoke(hasOpenGroup)
    }
    DisposableEffect(onThreadOpenChanged) {
        onDispose {
            onThreadOpenChanged?.invoke(false)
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

    var groupSearchQuery by remember { mutableStateOf("") }
    var groupSortMode by remember { mutableStateOf(GroupListSortMode.RECENT_ACTIVITY) }

    val displayedGroups = remember(
        allGroups,
        groupSearchQuery,
        groupSortMode,
        activeSessions,
        groupChat,
        groupNotices,
        unreadGroups,
        unreadGroupNotices,
    ) {
        GroupListSortFilter.filterAndSort(
            groups = allGroups,
            query = groupSearchQuery,
            sortMode = groupSortMode,
            activeSessions = activeSessions,
            groupChat = groupChat,
            groupNotices = groupNotices,
            unreadChatCounts = unreadGroups,
            unreadNoticeCounts = unreadGroupNotices,
        )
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
        if (look.look.chips && gid == null && displayedGroups.isNotEmpty()) {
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
                    for (g in displayedGroups) {
                        ThemedHudChip(
                            label = g.name.ifBlank { "—" },
                            icon = if (g.id in activeSessions) Icons.Filled.Groups else null,
                            selected = false,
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
                        actionLabel = stringResource(R.string.shell_split_cockpit_pane_search),
                        onAction = { host.requestAppNavigation(tab = "SEARCH") },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("group_empty_state"),
                    )
                }
                return
            }

            GroupSearchAndSortControls(
                query = groupSearchQuery,
                onQueryChange = { groupSearchQuery = it },
                sortMode = groupSortMode,
                onSortModeChange = { groupSortMode = it },
                worldInput = host.worldInput,
                testTagPrefix = "group_chat",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )

            if (displayedGroups.isEmpty()) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    GroupEmptyFilterState(
                        query = groupSearchQuery,
                        onReset = { groupSearchQuery = "" },
                        testTagPrefix = "group_chat",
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
                    items(displayedGroups, key = { it.id }) { g ->
                        val messages = groupChat[g.id].orEmpty()
                        val last = messages.lastOrNull()
                        val isActive = g.id in activeSessions
                        val isSilenced = groupSilenceState.isSilenced(g.id, silenceClockMs)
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
                                        if (isSilenced) {
                                            Icon(
                                                imageVector = Icons.Filled.NotificationsOff,
                                                contentDescription = stringResource(R.string.group_chat_muted_cd),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .size(16.dp)
                                                    .testTag("group_chat_muted_icon_${g.id}"),
                                            )
                                        }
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
            val resolvedGroupName = groups.firstOrNull { it.id == gid }?.name?.takeIf { it.isNotBlank() }
                ?: openGroupName.ifBlank { "—" }
            val queueFullMsg = stringResource(R.string.chat_queue_full_error)
            val chatDrafts by host.chatDrafts.drafts.collectAsState()
            val groupDraftKey = ChatDraftKey.Group(gid)
            val text = chatDrafts[groupDraftKey].orEmpty()
            var groupError by remember(gid) { mutableStateOf<String?>(null) }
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

                val lines = groupChat[gid].orEmpty()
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
                val groupScope = rememberCoroutineScope()
                val groupConversationId = ChatTranslationController.groupConversationId(gid.toString())
                val autoThreadIds by host.chatTranslationAutoThreadIds.collectAsState()
                val groupAutoTranslate = groupConversationId in autoThreadIds
                val targetLang by host.chatTranslationTargetLanguage.collectAsState()
                val translationStates by host.chatTranslationController.messageStates.collectAsState()
                val detectedLanguages by host.chatTranslationController.conversationDetectedLanguages.collectAsState()
                val detectedSourceLang = detectedLanguages[groupConversationId]
                var replyTranslateEnabled by rememberSaveable(gid) { mutableStateOf(false) }
                var replyLanguageCode by rememberSaveable(gid) {
                    mutableStateOf(detectedSourceLang ?: if (targetLang == "es") "en" else "es")
                }
                var showReplyLanguagePicker by rememberSaveable(gid) { mutableStateOf(false) }
                LaunchedEffect(detectedSourceLang) {
                    if (!replyTranslateEnabled && !detectedSourceLang.isNullOrBlank() && detectedSourceLang != targetLang) {
                        replyLanguageCode = detectedSourceLang
                    }
                }
                val outgoingPreview = rememberOutgoingTranslationPreview(
                    host = host,
                    enabled = replyTranslateEnabled,
                    draftText = text,
                    replyLanguageCode = replyLanguageCode,
                    isLocalChat = false,
                )
                LaunchedEffect(groupAutoTranslate, lines, targetLang, groupConversationId) {
                    if (groupAutoTranslate) {
                        for (entry in lines.takeLast(30)) {
                            host.chatTranslationController.autoTranslateIncoming(
                                conversationId = groupConversationId,
                                messageId = entry.id,
                                rawText = entry.text,
                                isOutgoing = entry.outgoing,
                                isSystemMessage = false,
                            )
                        }
                    }
                }
                val groupMicPermRequester = rememberMicrophonePermissionRequester(
                    host = host,
                    reason = MicrophonePermissionReason.VOICE,
                )
                fun startGroupVoiceCall() {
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

                var showGroupOverflowMenu by remember(gid) { mutableStateOf(false) }
                var showGroupMuteMenu by remember(gid) { mutableStateOf(false) }
                val activeSilenceRule = groupSilenceState.activeRuleFor(gid, silenceClockMs)

                Column(Modifier.weight(1f).fillMaxWidth().testTag("group_session_view")) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ThemedIconButton(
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
                        ThemedIconButton(
                            onClick = {
                                groupMicPermRequester.request(
                                    onGranted = { startGroupVoiceCall() },
                                    onDenied = {
                                        host.session.voice.setMicrophoneMuted(true)
                                        startGroupVoiceCall()
                                    },
                                )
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
                        Box {
                            ThemedIconButton(
                                onClick = { showGroupOverflowMenu = true },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("group_header_more_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.tab_more),
                                )
                            }
                            DropdownMenu(
                                expanded = showGroupOverflowMenu,
                                onDismissRequest = { showGroupOverflowMenu = false },
                                modifier = Modifier.testTag("group_header_more_menu"),
                            ) {
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.social_chat_roster)) },
                                    leadingIcon = {
                                        Icon(Icons.Filled.Groups, contentDescription = null)
                                    },
                                    trailingIcon = if (showRoster) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        showGroupOverflowMenu = false
                                        showRoster = !showRoster
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_roster_toggle"),
                                )
                                val muteMenuLabel = when (activeSilenceRule) {
                                    null -> stringResource(R.string.group_mute_chip_label)

                                    GroupSilenceRule.Indefinite -> stringResource(R.string.group_mute_status_indefinite)

                                    GroupSilenceRule.UntilRelog -> stringResource(R.string.group_mute_status_until_relog)

                                    is GroupSilenceRule.SnoozedUntil -> {
                                        val mins = GroupChatSilenceState.remainingMinutes(
                                            activeSilenceRule.expiresAtMs,
                                            silenceClockMs,
                                        )
                                        pluralStringResource(R.plurals.group_mute_status_snoozed_short, mins, mins)
                                    }
                                }
                                ThemedDropdownMenuItem(
                                    text = { Text(muteMenuLabel) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (activeSilenceRule != null) {
                                                Icons.Filled.NotificationsOff
                                            } else {
                                                Icons.Filled.Notifications
                                            },
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showGroupOverflowMenu = false
                                        showGroupMuteMenu = true
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_overflow_mute_item"),
                                )
                                val groupAutoTranslateLabel = if (
                                    groupAutoTranslate &&
                                    !detectedSourceLang.isNullOrBlank() &&
                                    detectedSourceLang != targetLang
                                ) {
                                    stringResource(
                                        R.string.social_chat_auto_translate_pair,
                                        detectedSourceLang.uppercase(Locale.ROOT),
                                        targetLang.uppercase(Locale.ROOT),
                                    )
                                } else if (groupAutoTranslate) {
                                    stringResource(
                                        R.string.social_chat_auto_translate_target,
                                        targetLang.uppercase(Locale.ROOT),
                                    )
                                } else {
                                    stringResource(R.string.social_chat_auto_translate_chip)
                                }
                                ThemedDropdownMenuItem(
                                    text = { Text(groupAutoTranslateLabel) },
                                    leadingIcon = {
                                        Icon(Icons.Filled.Translate, contentDescription = null)
                                    },
                                    trailingIcon = if (groupAutoTranslate) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        showGroupOverflowMenu = false
                                        host.toggleChatTranslationThreadAuto(groupConversationId)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_auto_translate_chip"),
                                )
                                ThemedDropdownMenuItem(
                                    text = {
                                        Text(
                                            pluralStringResource(
                                                R.plurals.chat_group_notices_button,
                                                sessionNotices.size,
                                                sessionNotices.size,
                                            ),
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Filled.Campaign, contentDescription = null)
                                    },
                                    trailingIcon = if (showNotices) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        showGroupOverflowMenu = false
                                        showNotices = !showNotices
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_session_notices_toggle"),
                                )
                                if (onOpenFullLog != null) {
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(R.string.social_presence_and_logs_chat_im_logs)) },
                                        leadingIcon = {
                                            Icon(Icons.Filled.History, contentDescription = null)
                                        },
                                        onClick = {
                                            showGroupOverflowMenu = false
                                            onOpenFullLog()
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("group_overflow_logs_item"),
                                    )
                                }
                                if (gid in activeSessions) {
                                    ThemedDropdownMenuItem(
                                        enabled = isConnected,
                                        text = {
                                            Text(
                                                text = stringResource(R.string.social_chat_leave),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        onClick = {
                                            showGroupOverflowMenu = false
                                            if (runConnectedSessionAction(
                                                    session = host.session,
                                                    disconnectedMessage = disconnectedMsg,
                                                    onDisconnected = { groupError = it },
                                                ) {
                                                    host.session.leaveGroupSession(gid)
                                                }
                                            ) {
                                                host.chatDrafts.clear(groupDraftKey)
                                                openGroupId = null
                                            }
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("group_session_leave_button"),
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showGroupMuteMenu,
                                onDismissRequest = { showGroupMuteMenu = false },
                                modifier = Modifier.testTag("group_mute_options_menu"),
                            ) {
                                if (activeSilenceRule != null) {
                                    ThemedDropdownMenuItem(
                                        text = { Text(stringResource(R.string.group_mute_option_unmute)) },
                                        onClick = {
                                            showGroupMuteMenu = false
                                            host.unmuteGroup(gid)
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("group_mute_option_unmute"),
                                    )
                                }
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_mute_option_15m)) },
                                    onClick = {
                                        showGroupMuteMenu = false
                                        host.silenceGroup(gid, GroupSilenceDuration.FIFTEEN_MINUTES)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_mute_option_15m"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_mute_option_1h)) },
                                    onClick = {
                                        showGroupMuteMenu = false
                                        host.silenceGroup(gid, GroupSilenceDuration.ONE_HOUR)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_mute_option_1h"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_mute_option_until_relog)) },
                                    onClick = {
                                        showGroupMuteMenu = false
                                        host.silenceGroup(gid, GroupSilenceDuration.UNTIL_RELOG)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_mute_option_until_relog"),
                                )
                                ThemedDropdownMenuItem(
                                    text = { Text(stringResource(R.string.group_mute_option_indefinite)) },
                                    onClick = {
                                        showGroupMuteMenu = false
                                        host.silenceGroup(gid, GroupSilenceDuration.INDEFINITE)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("group_mute_option_indefinite"),
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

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
                                        GroupNoticeCard(notice = notice, host = host, exportScope = groupScope, showGroupName = false)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    val queuedMessages by host.outboundChatQueue.pendingMessages.collectAsState()
                    val groupQueued = remember(queuedMessages, gid) {
                        queuedMessages.filter { (it.target as? OutboundChatTarget.GroupChat)?.groupId == gid }
                    }
                    val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
                    val keywordMatcher = remember(keywordAlertConfig, host.session.selfName) {
                        KeywordAlertMatcher.compile(keywordAlertConfig, host.session.selfName)
                    }
                    val keywordAlertStyle = resolveKeywordAlertStyle(keywordAlertConfig.highlightStyle)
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
                                conversationKey = gid,
                                selfId = host.session.selfId,
                                mutedIds = mutedIds,
                                queuedMessages = groupQueued,
                                onCancelQueued = { val _ = host.cancelQueuedChatMessage(it) },
                                keywordMatcher = keywordMatcher,
                                keywordScope = KeywordAlertScope.GROUP_CHAT,
                                keywordHighlightColor = keywordAlertStyle.spanForeground,
                                keywordAlertStyle = keywordAlertStyle,
                                onOpenProfile = { senderId, senderName -> host.openProfile(senderId, senderName) },
                                onSendIm = onSendIm,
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
                                resolveContactSet = { id, isBlocked -> host.resolveContactSet(id, isBlocked) },
                                resolveGroupName = { id -> host.session.groups.value.firstOrNull { it.id == id }?.name },
                                onOpenFullLog = onOpenFullLog,
                                translationStates = translationStates,
                                onTranslateMessage = { msgId, body ->
                                    host.chatTranslationController.translateMessage(
                                        messageId = msgId,
                                        rawText = body,
                                        conversationId = groupConversationId,
                                    )
                                },
                                onToggleOriginal = { msgId -> host.chatTranslationController.toggleShowOriginal(msgId) },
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
                                    LiveGroupRosterPanel(
                                        host = host,
                                        groupId = gid,
                                        groupName = resolvedGroupName,
                                        lines = lines,
                                        mutedIds = mutedIds,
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
                                    LiveGroupRosterPanel(
                                        host = host,
                                        groupId = gid,
                                        groupName = resolvedGroupName,
                                        lines = lines,
                                        mutedIds = mutedIds,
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

                    if (showReplyLanguagePicker) {
                        TranslationTargetLanguageSheet(
                            selectedCode = replyLanguageCode,
                            onSelect = { code ->
                                replyLanguageCode = code
                                showReplyLanguagePicker = false
                            },
                            onDismiss = { showReplyLanguagePicker = false },
                        )
                    }

                    Composer(
                        host = host,
                        text = text,
                        onText = {
                            host.chatDrafts.setDraft(groupDraftKey, it)
                            groupError = null
                        },
                        hint = stringResource(R.string.chat_message_hint, resolvedGroupName),
                        errorMessage = groupError,
                        onFocusChange = { host.worldInput.textInputFocused = it },
                        dictationKey = groupDraftKey,
                        canAutoSend = isConnected || host.canQueueOutboundChat(),
                        onDictationError = { groupError = it },
                        replyTranslateEnabled = replyTranslateEnabled,
                        onToggleReplyTranslate = { replyTranslateEnabled = !replyTranslateEnabled },
                        previewBanner = if (replyTranslateEnabled) {
                            {
                                OutgoingTranslationPreviewStrip(
                                    replyLanguageCode = replyLanguageCode,
                                    previewState = outgoingPreview,
                                    onPickLanguage = { showReplyLanguagePicker = true },
                                    onClose = { replyTranslateEnabled = false },
                                )
                            }
                        } else {
                            null
                        },
                    ) { outgoingText ->
                        val payload = if (
                            replyTranslateEnabled &&
                            outgoingText == text &&
                            !outgoingPreview.isExcluded &&
                            !outgoingPreview.translatedText.isNullOrBlank()
                        ) {
                            outgoingPreview.translatedText
                        } else {
                            outgoingText
                        }
                        if (host.canQueueOutboundChat()) {
                            val enqueued = host.enqueueGroupChat(groupId = gid, text = payload, groupName = resolvedGroupName)
                            if (enqueued != null) {
                                groupError = null
                                host.chatDrafts.clear(groupDraftKey)
                            } else {
                                groupError = queueFullMsg
                            }
                        } else if (runConnectedSessionAction(
                                session = host.session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { groupError = it },
                            ) {
                                host.session.sendGroupChat(gid, payload)
                            }
                        ) {
                            groupError = null
                            host.chatDrafts.clear(groupDraftKey)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveGroupRosterPanel(
    host: ViewerHost,
    groupId: UUID,
    groupName: String,
    lines: List<GroupChatEntry>,
    mutedIds: Set<UUID>,
    onClose: () -> Unit,
    onOpenProfile: (UUID, String) -> Unit,
    onToggleBlock: (UUID, String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val fallbackError = stringResource(R.string.social_chat_group_roster_moderation_failed)
    var pendingMuteOverrides by remember(groupId) { mutableStateOf<Map<UUID, Pair<Boolean, Boolean>>>(emptyMap()) }
    var moderationError by remember(groupId) { mutableStateOf<String?>(null) }

    val groups by host.session.groups.collectAsState()
    val groupRosters by host.session.groupSessionRosters.collectAsState()
    val liveRoster = remember(groupRosters, groupId) { groupRosters[groupId].orEmpty() }
    val canModerate = remember(groupId, host.session.selfId, groups, liveRoster) {
        isLocalGroupModerator(
            groupId = groupId,
            selfId = host.session.selfId,
            groups = groups,
            liveRoster = liveRoster,
        )
    }

    GroupRosterStateCollector(
        lines = lines,
        friendsFlow = host.session.friends,
        nearbyFlow = host.session.nearby,
        contactsFlow = host.contacts,
        mutedIds = mutedIds,
        selfId = host.session.selfId,
        liveParticipants = liveRoster,
        knownNamesFlow = host.session.knownNames,
    ) { rosterParticipants ->
        GroupRosterPanel(
            groupName = groupName,
            participants = rosterParticipants,
            onClose = onClose,
            onOpenProfile = onOpenProfile,
            onToggleBlock = onToggleBlock,
            canModerate = canModerate,
            pendingMuteOverrides = pendingMuteOverrides,
            moderationError = moderationError,
            onDismissError = { moderationError = null },
            onToggleGroupMute = { targetId, nextTextMuted, nextVoiceMuted ->
                moderationError = null
                pendingMuteOverrides = pendingMuteOverrides + (targetId to (nextTextMuted to nextVoiceMuted))
                scope.launch {
                    val result = host.session.setGroupParticipantMute(
                        groupId = groupId,
                        targetAgentId = targetId,
                        muteText = nextTextMuted,
                        muteVoice = nextVoiceMuted,
                    )
                    pendingMuteOverrides = pendingMuteOverrides - targetId
                    if (!result.ok) {
                        moderationError = result.errorMessage ?: fallbackError
                    }
                }
            },
            modifier = modifier,
        )
    }
}

@Composable
internal fun GroupRosterStateCollector(
    lines: List<GroupChatEntry>,
    friendsFlow: StateFlow<List<Friend>>,
    nearbyFlow: StateFlow<List<NearbyAvatar>>,
    contactsFlow: StateFlow<List<Contact>>,
    mutedIds: Set<UUID>,
    selfId: UUID?,
    onComposed: (() -> Unit)? = null,
    liveParticipants: Map<UUID, GroupSessionParticipant> = emptyMap(),
    knownNamesFlow: StateFlow<Map<UUID, String>>? = null,
    content: @Composable (List<GroupRosterParticipant>) -> Unit,
) {
    onComposed?.invoke()
    val friends by friendsFlow.collectAsState()
    val nearby by nearbyFlow.collectAsState()
    val contacts by contactsFlow.collectAsState()
    val knownNames = knownNamesFlow?.collectAsState()?.value.orEmpty()
    val rosterParticipants = remember(lines, friends, nearby, contacts, mutedIds, selfId, liveParticipants, knownNames) {
        buildGroupRosterParticipants(
            lines = lines,
            friends = friends,
            nearby = nearby,
            contacts = contacts,
            mutedIds = mutedIds,
            selfId = selfId,
            liveParticipants = liveParticipants,
            knownNames = knownNames,
        )
    }
    content(rosterParticipants)
}

internal data class TranscriptMessage(
    val id: Long,
    val timestampMs: Long,
    val outgoing: Boolean,
    val senderHeader: String,
    val bodyText: String,
    val senderId: UUID?,
    val actionSenderName: String,
    val isObject: Boolean,
    val isHistorical: Boolean,
    val isSystem: Boolean = false,
)

internal fun ChatEntry.toTranscriptMessage(): TranscriptMessage {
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
        isSystem = kind == ChatKind.SYSTEM,
    )
}

internal fun GroupChatEntry.toTranscriptMessage(): TranscriptMessage {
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

internal fun ConferenceChatEntry.toTranscriptMessage(): TranscriptMessage {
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
        isHistorical = false,
    )
}

internal fun canSendImForMessage(
    readOnly: Boolean,
    hasSendImHandler: Boolean,
    msg: TranscriptMessage,
    selfId: UUID?,
): Boolean = !readOnly &&
    hasSendImHandler &&
    !msg.outgoing &&
    !msg.isObject &&
    !msg.isSystem &&
    msg.senderId != null &&
    msg.senderId != app.linkpoint.core.net.Messages.NULL_UUID &&
    msg.senderId != selfId

private fun openDirectImThread(
    host: ViewerHost,
    id: UUID,
    name: String,
) {
    host.imTarget.value = id to name.ifBlank { "Resident" }
    host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TranscriptList(
    messages: List<TranscriptMessage>,
    emptyMessage: String,
    clipboardLabel: String,
    rowTestTagPrefix: String,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    onCopiedMessage: ((String) -> Unit)? = null,
    selfId: UUID? = null,
    mutedIds: Set<UUID> = emptySet(),
    pendingLures: List<PendingOffer.Lure> = emptyList(),
    onAcceptLure: ((PendingOffer.Lure) -> Unit)? = null,
    onDeclineLure: ((PendingOffer.Lure) -> Unit)? = null,
    onToggleBlock: ((id: UUID, name: String, isObject: Boolean, currentlyMuted: Boolean) -> Unit)? = null,
    onOpenProfile: ((id: UUID, name: String) -> Unit)? = null,
    onSendIm: ((id: UUID, name: String) -> Unit)? = null,
    onTeleportLandmark: ((SlurlDestination) -> Unit)? = null,
    onViewLandmarkOnMap: ((SlurlDestination) -> Unit)? = null,
    onSaveLandmark: ((SlurlDestination) -> Unit)? = null,
    onLinkClick: ((uri: String, sender: String) -> Unit)? = null,
    resolveAgentName: ((UUID) -> String?)? = null,
    resolveGroupName: ((UUID) -> String?)? = null,
    resolveContactSet: ((id: UUID, isBlocked: Boolean) -> ResolvedContactSetInfo)? = null,
    onOpenFullLog: (() -> Unit)? = null,
    translationStates: Map<Long, MessageTranslationState> = emptyMap(),
    onTranslateMessage: ((messageId: Long, bodyText: String) -> Unit)? = null,
    onToggleOriginal: ((messageId: Long) -> Unit)? = null,
    queuedMessages: List<QueuedChatMessage> = emptyList(),
    onCancelQueued: ((clientId: String) -> Unit)? = null,
    keywordMatcher: KeywordAlertMatcher? = null,
    keywordScope: KeywordAlertScope? = null,
    keywordHighlightColor: Color = MaterialTheme.colorScheme.secondary,
    keywordAlertStyle: ResolvedKeywordAlertStyle? = null,
    conversationKey: Any? = null,
    listState: LazyListState = rememberLazyListState(),
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val resolvedAlertStyle = remember(keywordAlertStyle, keywordHighlightColor, cs.surfaceContainer, cs.onSurface) {
        keywordAlertStyle ?: KeywordAlertStyleResolver.resolveFromAccent(
            rawAccent = keywordHighlightColor,
            baseSurface = cs.surfaceContainer,
            onSurface = cs.onSurface,
        )
    }
    val keywordAlertStateA11y = stringResource(R.string.chat_keyword_alert_state_a11y)
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var actionTarget by remember { mutableStateOf<ChatMessageActionTarget?>(null) }
    val dividerIndex = remember(messages) { findHistoryDividerIndex(messages.map { it.isHistorical }) }

    val scrollItems = remember(messages, queuedMessages, pendingLures) {
        buildList(messages.size + queuedMessages.size + pendingLures.size) {
            messages.forEach { add(TranscriptScrollItem(id = "msg_${it.id}", isOutgoing = it.outgoing)) }
            queuedMessages.forEach { add(TranscriptScrollItem(id = "queued_${it.clientId}", isOutgoing = true)) }
            pendingLures.forEach { add(TranscriptScrollItem(id = "lure_${it.id}", isOutgoing = false)) }
        }
    }
    val autoScroll = rememberTranscriptAutoScrollState(
        listState = listState,
        items = scrollItems,
        imeOpen = imeOpen,
        conversationKey = conversationKey,
    )

    if (!readOnly) {
        actionTarget?.let { target ->
            ChatMessageActionSheet(
                target = target,
                onDismiss = { actionTarget = null },
                onOpenProfile = { id, name -> onOpenProfile?.invoke(id, name) },
                onCopyMessage = { body -> copyTextToClipboard(context, clipboardLabel, body) },
                onToggleBlock = { id, name, isObject, currentlyMuted ->
                    onToggleBlock?.invoke(id, name, isObject, currentlyMuted)
                },
                onSendIm = onSendIm,
                onTranslateMessage = onTranslateMessage?.let { translate ->
                    { action -> translate(action.messageId, action.bodyText) }
                },
                onToggleOriginal = onToggleOriginal,
            )
        }
    }

    if (messages.isEmpty() && queuedMessages.isEmpty() && pendingLures.isEmpty()) {
        Box(modifier) {
            LinkpointStateBlock(
                message = emptyMessage,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
    }
    Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(messages, key = { _, msg -> msg.id }) { idx, msg ->
                val locale = Locale.getDefault()
                val time = remember(msg.timestampMs, locale) {
                    LocaleFormatters.formatLocalizedShortTime(msg.timestampMs, locale = locale)
                }
                val senderId = msg.senderId
                val canBlock = !readOnly && onToggleBlock != null && !msg.outgoing && senderId != null && senderId != selfId
                val canSendIm = canSendImForMessage(
                    readOnly = readOnly,
                    hasSendImHandler = onSendIm != null,
                    msg = msg,
                    selfId = selfId,
                )
                val isMuted = senderId != null && senderId in mutedIds
                val landmarks = remember(msg.bodyText, readOnly) {
                    if (readOnly) emptyList() else extractSlurlDestinations(msg.bodyText)
                }
                val translationState = if (readOnly) null else translationStates[msg.id]
                val translatedEntry = translationState as? MessageTranslationState.Translated
                val canTranslate = !readOnly && onTranslateMessage != null && !TranslationExclusionPolicy.shouldExclude(
                    text = msg.bodyText,
                    isSystemMessage = msg.isSystem,
                )
                val displayBody = if (translatedEntry != null && !translatedEntry.showingOriginal) {
                    translatedEntry.translatedText
                } else {
                    msg.bodyText
                }
                val copyMessage = {
                    if (copyTextToClipboard(context, clipboardLabel, msg.bodyText)) {
                        onCopiedMessage?.invoke(msg.bodyText)
                    }
                }
                val openActions = {
                    if (readOnly) {
                        copyMessage()
                    } else {
                        actionTarget = ChatMessageActionTarget(
                            messageId = msg.id,
                            senderId = senderId,
                            senderName = msg.actionSenderName,
                            bodyText = msg.bodyText,
                            isOutgoing = msg.outgoing,
                            isObject = msg.isObject,
                            canBlock = canBlock,
                            isMuted = isMuted,
                            canSendIm = canSendIm,
                            canTranslate = canTranslate,
                            isTranslated = translatedEntry != null,
                            showingOriginal = translatedEntry?.showingOriginal == true,
                        )
                    }
                }
                val isKeywordMatch = remember(
                    msg.id,
                    msg.bodyText,
                    msg.outgoing,
                    isMuted,
                    keywordMatcher,
                    keywordScope,
                ) {
                    !msg.outgoing &&
                        !isMuted &&
                        keywordMatcher != null &&
                        keywordScope != null &&
                        keywordMatcher.matches(msg.bodyText, keywordScope)
                }
                val bubbleBg = when {
                    isKeywordMatch && msg.isHistorical -> resolvedAlertStyle.historicalBubbleSurface
                    isKeywordMatch -> resolvedAlertStyle.bubbleSurface
                    msg.isHistorical && msg.outgoing -> cs.primaryContainer.copy(alpha = 0.12f)
                    msg.isHistorical -> cs.surfaceContainerLow
                    msg.outgoing -> cs.primaryContainer.copy(alpha = 0.22f)
                    else -> cs.surfaceContainer
                }
                val bubbleBorder = when {
                    isKeywordMatch && msg.isHistorical -> resolvedAlertStyle.historicalBubbleBorder
                    isKeywordMatch -> resolvedAlertStyle.bubbleBorder
                    msg.isHistorical && msg.outgoing -> cs.primary.copy(alpha = 0.24f)
                    msg.isHistorical -> cs.outlineVariant.copy(alpha = 0.40f)
                    msg.outgoing -> cs.primary.copy(alpha = 0.35f)
                    else -> cs.outlineVariant.copy(alpha = 0.45f)
                }
                val senderSetInfo = if (!msg.outgoing && !msg.isObject && !msg.isSystem && senderId != null) {
                    resolveContactSet?.invoke(senderId, isMuted)
                } else {
                    null
                }
                val effectiveSenderHeader = senderSetInfo?.alias?.takeIf { it.isNotBlank() } ?: msg.senderHeader
                val senderColor = when {
                    !isMuted && !msg.isHistorical && senderSetInfo?.colorArgb != null -> Color(senderSetInfo.colorArgb!!)
                    msg.isHistorical && msg.outgoing -> cs.primary.copy(alpha = 0.90f)
                    msg.isHistorical -> cs.onSurfaceVariant
                    msg.outgoing -> cs.primary
                    else -> cs.onSurface
                }
                val bodyColor = when {
                    isKeywordMatch && msg.isHistorical -> resolvedAlertStyle.historicalBodyText
                    isKeywordMatch -> resolvedAlertStyle.bodyText
                    msg.isHistorical -> cs.onSurface.copy(alpha = 0.86f)
                    else -> cs.onSurface
                }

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
                            text = effectiveSenderHeader,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = senderColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        val primarySet = senderSetInfo?.primarySet
                        if (!isMuted && primarySet != null) {
                            Spacer(Modifier.width(6.dp))
                            ContactSetBadge(
                                set = primarySet,
                                modifier = Modifier.testTag("chat_set_badge_${msg.id}"),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "· $time",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (isKeywordMatch) {
                            Spacer(Modifier.width(6.dp))
                            KeywordAlertBadge(
                                style = resolvedAlertStyle,
                                modifier = Modifier.testTag("chat_keyword_alert_badge_${msg.id}"),
                            )
                        }
                    }
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = bubbleBg,
                        border = BorderStroke(1.dp, bubbleBorder),
                        modifier = Modifier
                            .then(if (msg.outgoing) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
                            .clip(MaterialTheme.shapes.medium)
                            .semantics {
                                if (isKeywordMatch) {
                                    stateDescription = keywordAlertStateA11y
                                }
                            }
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
                            if (readOnly) {
                                Text(
                                    text = msg.bodyText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = bodyColor,
                                )
                            } else {
                                LinkifiedMessageText(
                                    messageId = msg.id,
                                    rawText = displayBody,
                                    onLinkClick = { uri -> onLinkClick?.invoke(uri, msg.senderHeader) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = bodyColor,
                                    resolveAgentName = resolveAgentName,
                                    resolveGroupName = resolveGroupName,
                                    keywordMatcher = if (!msg.outgoing && !isMuted) keywordMatcher else null,
                                    keywordScope = keywordScope,
                                    keywordHighlightColor = resolvedAlertStyle.spanForeground,
                                    keywordAlertStyle = resolvedAlertStyle,
                                )
                                if (translationState != null) {
                                    InlineTranslationFooter(
                                        messageId = msg.id,
                                        state = translationState,
                                        onToggleOriginal = { onToggleOriginal?.invoke(msg.id) },
                                        onRetry = { onTranslateMessage?.invoke(msg.id, msg.bodyText) },
                                    )
                                }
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
                    }
                    if (dividerIndex == idx) {
                        PreviousSessionDivider(onOpenFullLog = onOpenFullLog)
                    }
                }
            }
            items(queuedMessages, key = { "queued_${it.clientId}" }) { queued ->
                QueuedChatBubble(
                    queued = queued,
                    onCancel = onCancelQueued?.let { cancel -> { cancel(queued.clientId) } },
                )
            }
            items(pendingLures, key = { "lure_${it.id}" }) { lure ->
                LureCard(
                    lure = lure,
                    onAccept = { onAcceptLure?.invoke(lure) },
                    onDecline = { onDeclineLure?.invoke(lure) },
                )
            }
        }
        TranscriptJumpToBottomPill(
            visible = autoScroll.showJumpPill,
            unreadBelowCount = autoScroll.unreadBelowCount,
            onClick = autoScroll.jumpToBottom,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 12.dp),
        )
    }
}

@Composable
private fun QueuedChatBubble(
    queued: QueuedChatMessage,
    onCancel: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val isFailed = queued.status == QueuedChatStatus.FAILED
    val statusText = when (queued.status) {
        QueuedChatStatus.PENDING -> stringResource(R.string.chat_queued_will_send_on_reconnect)
        QueuedChatStatus.SENDING -> stringResource(R.string.chat_queued_sending)
        QueuedChatStatus.FAILED -> stringResource(R.string.chat_queued_failed)
    }
    val accentColor = if (isFailed) cs.error else lp.warn
    val bubbleBg = if (isFailed) cs.errorContainer.copy(alpha = 0.28f) else lp.warn.copy(alpha = 0.12f)
    val bubbleBorder = accentColor.copy(alpha = 0.50f)
    val locale = Locale.getDefault()
    val time = remember(queued.enqueuedAtMs, locale) {
        LocaleFormatters.formatLocalizedShortTime(queued.enqueuedAtMs, locale = locale)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_queued_row_${queued.clientId}"),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .semantics(mergeDescendants = true) {},
        ) {
            Icon(
                imageVector = if (isFailed) Icons.Filled.SyncProblem else Icons.Filled.Schedule,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = queued.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
                if (onCancel != null && queued.status != QueuedChatStatus.SENDING) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        ThemedButton(
                            onClick = onCancel,
                            variant = ThemedButtonVariant.TEXT,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("chat_queued_cancel_${queued.clientId}"),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_queued_cancel),
                                style = MaterialTheme.typography.labelMedium,
                                color = accentColor,
                            )
                        }
                    }
                }
            }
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
    host: ViewerHost,
    text: String,
    onText: (String) -> Unit,
    hint: String,
    errorMessage: String? = null,
    onFocusChange: (Boolean) -> Unit = {},
    dictationKey: Any = Unit,
    canAutoSend: Boolean = true,
    onDictationError: ((String) -> Unit)? = null,
    leadingControl: (@Composable () -> Unit)? = null,
    replyTranslateEnabled: Boolean = false,
    onToggleReplyTranslate: (() -> Unit)? = null,
    previewBanner: (@Composable () -> Unit)? = null,
    onSend: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val performHaptic = rememberHapticPerformer()
    val autoSendDictatedChat by host.autoSendDictatedChat.collectAsState()
    val testHooks = LocalComposerDictationTestHooks.current
    val speechRecognitionAvailable = remember(context, testHooks) {
        testHooks?.isAvailable ?: AndroidSpeechRecognizerClient.isRecognitionAvailable(context)
    }
    val dictationController = remember(context, host.session.voice, testHooks) {
        testHooks?.controllerFactory?.invoke()
            ?: ChatVoiceDictationController(
                context = context,
                voiceController = host.session.voice,
            )
    }
    val dictationState by dictationController.state.collectAsState()
    var dictationBaseText by rememberSaveable { mutableStateOf("") }
    var lastHandledDictationSeq by remember(dictationController) { mutableLongStateOf(0L) }
    val micPermissionDeniedMsg = stringResource(R.string.world_world_chat_bar_dictate_permission_denied)
    val dictateMicRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.DICTATION,
    )

    DisposableEffect(lifecycleOwner, dictationController) {
        lifecycleOwner.lifecycle.addObserver(dictationController)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(dictationController)
            dictationController.release()
        }
    }
    DisposableEffect(dictationKey, dictationController) {
        onDispose {
            dictationController.cancel()
        }
    }

    fun startDictation() {
        dictationBaseText = text
        performHaptic(HapticEffect.TOGGLE_ON)
        dictationController.startListening()
    }

    fun sendWithText(outgoingText: String) {
        if (dictationState is DictationState.Listening) {
            dictationController.cancel()
        }
        onSend(outgoingText)
    }

    LaunchedEffect(dictationState) {
        when (val ds = dictationState) {
            is DictationState.Listening -> {
                if (ds.partialText.isNotEmpty()) {
                    onText(mergeDictatedText(dictationBaseText, ds.partialText))
                }
            }

            is DictationState.Result -> {
                if (ds.sequence != lastHandledDictationSeq) {
                    lastHandledDictationSeq = ds.sequence
                    val merged = mergeDictatedText(dictationBaseText, ds.finalText)
                    onText(merged)
                    dictationController.acknowledgeOutcome()
                    if (autoSendDictatedChat && canAutoSend && merged.isNotBlank()) {
                        onSend(merged)
                    } else {
                        performHaptic(HapticEffect.CONFIRM)
                    }
                }
            }

            is DictationState.Error -> {
                if (ds.sequence != lastHandledDictationSeq) {
                    lastHandledDictationSeq = ds.sequence
                    performHaptic(HapticEffect.REJECT)
                    onDictationError?.invoke(ds.message)
                    dictationController.acknowledgeOutcome()
                }
            }

            DictationState.Idle -> Unit
        }
    }

    var isFocused by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            if (isFocused) onFocusChange(false)
        }
    }
    Surface(
        color = cs.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_composer_bar"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            val listeningState = dictationState as? DictationState.Listening
            if (listeningState != null) {
                val listeningLabel = if (listeningState.voiceMicTemporarilyMuted) {
                    stringResource(R.string.world_world_chat_bar_dictate_listening_voice_muted)
                } else {
                    stringResource(R.string.world_world_chat_bar_dictate_listening)
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.primaryContainer,
                    contentColor = cs.onPrimaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("chat_composer_dictate_status")
                        .linkpointPoliteStatus(listeningLabel),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = listeningLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            previewBanner?.invoke()
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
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
                    accessibilityLabel = hint,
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
                            if (text.isNotBlank()) sendWithText(text)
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
                if (speechRecognitionAvailable) {
                    val isListening = dictationState is DictationState.Listening
                    val dictateStateLabel = if (isListening) {
                        stringResource(R.string.world_world_chat_bar_dictate_state_listening)
                    } else {
                        stringResource(R.string.world_world_chat_bar_dictate_state_idle)
                    }
                    ThemedIconButton(
                        onClick = {
                            if (isListening) {
                                performHaptic(HapticEffect.TOGGLE_OFF)
                                dictationController.stopListening()
                            } else {
                                dictateMicRequester.request(
                                    onGranted = { startDictation() },
                                    onDenied = {
                                        performHaptic(HapticEffect.REJECT)
                                        onDictationError?.invoke(micPermissionDeniedMsg)
                                    },
                                )
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                                minHeight = AccessibleControlsDefaults.MIN_CONTROL_ROW_HEIGHT,
                            )
                            .semantics { stateDescription = dictateStateLabel }
                            .testTag("chat_composer_dictate"),
                    ) {
                        Icon(
                            imageVector = if (isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                            contentDescription = if (isListening) {
                                stringResource(R.string.world_world_chat_bar_dictate_stop)
                            } else {
                                stringResource(R.string.world_world_chat_bar_dictate_start)
                            },
                            tint = if (isListening) cs.error else cs.onSurfaceVariant,
                        )
                    }
                }
                if (onToggleReplyTranslate != null) {
                    ThemedIconButton(
                        onClick = onToggleReplyTranslate,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("chat_composer_translate_toggle"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Translate,
                            contentDescription = stringResource(R.string.social_chat_reply_translate_toggle_cd),
                            tint = if (replyTranslateEnabled) {
                                cs.primary
                            } else {
                                cs.onSurfaceVariant
                            },
                        )
                    }
                }
                ThemedIconButton(
                    onClick = { sendWithText(text) },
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

@Composable
internal fun GroupMuteSnoozeHeaderChip(
    activeRule: GroupSilenceRule?,
    nowMs: Long,
    onSilence: (GroupSilenceDuration) -> Unit,
    onUnmute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val label = when (activeRule) {
        null -> stringResource(R.string.group_mute_chip_label)

        GroupSilenceRule.Indefinite -> stringResource(R.string.group_mute_status_indefinite)

        GroupSilenceRule.UntilRelog -> stringResource(R.string.group_mute_status_until_relog)

        is GroupSilenceRule.SnoozedUntil -> {
            val mins = GroupChatSilenceState.remainingMinutes(activeRule.expiresAtMs, nowMs)
            pluralStringResource(R.plurals.group_mute_status_snoozed_short, mins, mins)
        }
    }
    val chipCd = stringResource(R.string.group_mute_chip_cd)
    Box(modifier = modifier) {
        ThemedHudChip(
            label = label,
            icon = if (activeRule != null) Icons.Filled.NotificationsOff else Icons.Filled.Notifications,
            active = activeRule != null,
            contentDescription = "$chipCd, $label",
            stateDescription = label,
            onClick = { menuExpanded = true },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("group_mute_snooze_chip"),
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (activeRule != null) {
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(R.string.group_mute_option_unmute)) },
                    onClick = {
                        menuExpanded = false
                        onUnmute()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_mute_option_unmute"),
                )
            }
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_15m)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.FIFTEEN_MINUTES)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_mute_option_15m"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_1h)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.ONE_HOUR)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_mute_option_1h"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_until_relog)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.UNTIL_RELOG)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_mute_option_until_relog"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_indefinite)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.INDEFINITE)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_mute_option_indefinite"),
            )
        }
    }
}
