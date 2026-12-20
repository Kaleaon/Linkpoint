package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.ui.text.style.TextAlign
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
import app.linkpoint.core.tools.LandmarkAssetParser
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedContactSetInfo
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.BackgroundNotificationManager
import app.linkpoint.viewer.ChatConversationKey
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.ChatNavigationStateStore
import app.linkpoint.viewer.KeywordAlertMatcher
import app.linkpoint.viewer.KeywordAlertScope
import app.linkpoint.viewer.NotificationDeepLink
import app.linkpoint.viewer.NotificationDestination
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.chat.ChatTranslationController
import app.linkpoint.viewer.chat.MessageTranslationState
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.GroupChatSilenceState
import app.linkpoint.viewer.data.GroupSilenceDuration
import app.linkpoint.viewer.data.GroupSilenceRule
import app.linkpoint.viewer.data.PersistedGroupSilence
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.KeywordAlertStyleResolver
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.ResolvedKeywordAlertStyle
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ChatAnnouncementCoalescer
import app.linkpoint.viewer.ui.components.ChatAnnouncementLabels
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.ImInboxEmptyFilterState
import app.linkpoint.viewer.ui.components.ImInboxFilterBar
import app.linkpoint.viewer.ui.components.InlineTranscriptSearchBar
import app.linkpoint.viewer.ui.components.KeywordAlertBadge
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LinkpointBadge
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.OverflowMenuAction
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SearchableTranscriptItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedOverflowActionMenu
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.TranscriptJumpToBottomPill
import app.linkpoint.viewer.ui.components.TranscriptScrollItem
import app.linkpoint.viewer.ui.components.TranscriptSearchField
import app.linkpoint.viewer.ui.components.TranscriptSearchHeaderButton
import app.linkpoint.viewer.ui.components.TranscriptSearchMatch
import app.linkpoint.viewer.ui.components.TranscriptSearchState
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioCombinedClickable
import app.linkpoint.viewer.ui.components.buildSearchHighlightedText
import app.linkpoint.viewer.ui.components.chatAnnouncementLabels
import app.linkpoint.viewer.ui.components.computeTranscriptSearchMatches
import app.linkpoint.viewer.ui.components.formatBadgeCount
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.matchesConferenceInboxQuery
import app.linkpoint.viewer.ui.components.matchesConferenceInviteInboxQuery
import app.linkpoint.viewer.ui.components.matchesImInboxQuery
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberPersistedTranscriptSearchState
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.components.rememberTranscriptAutoScrollState
import app.linkpoint.viewer.ui.components.transcriptSearchKeyShortcuts
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.voice.AndroidSpeechRecognizerClient
import app.linkpoint.viewer.voice.ChatVoiceDictationController
import app.linkpoint.viewer.voice.DictationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Declutter slice 2a (#2444): the voice bar is a permanent row duplicating the shell header
 * voice pill, so it only shows while voice is connecting, connected, failed, or PTT is active.
 * Voice join stays discoverable via the shell header voice pill when idle/closed.
 */
internal fun shouldShowChatVoiceBar(
    voiceState: VoiceSessionState,
    pttActive: Boolean = false,
): Boolean = pttActive ||
    voiceState == VoiceSessionState.CONNECTING ||
    voiceState == VoiceSessionState.CONNECTED ||
    voiceState == VoiceSessionState.FAILED

private data class PersistedChatListState(
    val listState: LazyListState,
    val initialAtBottom: Boolean,
)

@Composable
private fun rememberPersistedChatListState(
    store: ChatNavigationStateStore,
    conversationKey: ChatConversationKey,
): PersistedChatListState {
    val resetEpoch by store.resetEpoch.collectAsState()
    val persisted = remember(store, conversationKey, resetEpoch) {
        val anchor = store.scrollAnchorFor(conversationKey)
        PersistedChatListState(
            listState = if (anchor != null) {
                LazyListState(
                    firstVisibleItemIndex = anchor.firstVisibleItemIndex.coerceAtLeast(0),
                    firstVisibleItemScrollOffset = anchor.firstVisibleItemScrollOffset.coerceAtLeast(0),
                )
            } else {
                LazyListState()
            },
            initialAtBottom = anchor?.isAtBottom ?: true,
        )
    }
    DisposableEffect(store, conversationKey, persisted.listState, resetEpoch) {
        onDispose {
            val isAtBottom = if (persisted.listState.layoutInfo.totalItemsCount > 0) {
                !persisted.listState.canScrollForward
            } else {
                store.scrollAnchorFor(conversationKey)?.isAtBottom ?: true
            }
            store.setScrollAnchor(
                key = conversationKey,
                firstVisibleItemIndex = persisted.listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = persisted.listState.firstVisibleItemScrollOffset,
                isAtBottom = isAtBottom,
                expectedResetEpoch = resetEpoch,
            )
        }
    }
    return persisted
}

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
    val voicePttActive by host.session.voice.pttActive.collectAsState()
    val chat by host.session.chat.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val hideNearbyNames = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canShowNames()
    }
    val hiddenSenderFallback = stringResource(R.string.social_people_radar_legend_resident)
    val target by host.imTarget.collectAsState()
    val groupTarget by host.groupTarget.collectAsState()
    val conferenceTarget by host.conferenceTarget.collectAsState()
    val chatNavState by host.chatNavigationState.state.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_CHAT] ?: "local"
    val chatTabTarget by host.chatTabTarget.collectAsState()
    val chatAnnounceLabels = chatAnnouncementLabels()
    val coalescer = remember(chatAnnounceLabels) { ChatAnnouncementCoalescer(labels = chatAnnounceLabels) }
    var liveAnnouncement by remember { mutableStateOf("") }
    var pendingVersion by remember { mutableIntStateOf(0) }
    var activeImThreadName by rememberSaveable { mutableStateOf(chatNavState.activeImPeer?.peerName) }
    var activeGroupThreadName by rememberSaveable { mutableStateOf(chatNavState.activeGroup?.groupName) }
    val dragDropState = remember { ChatDragDropState() }
    var isImOrConferenceThreadOpen by rememberSaveable { mutableStateOf(chatNavState.hasOpenImOrConference) }
    var isGroupThreadOpen by rememberSaveable { mutableStateOf(chatNavState.activeGroup != null) }
    val isThreadOpen = when (activeSubView) {
        "local" -> false
        "im" -> chatNavState.hasOpenImOrConference || isImOrConferenceThreadOpen || target != null || conferenceTarget != null
        else -> chatNavState.activeGroup != null || isGroupThreadOpen || groupTarget != null
    }

    DisposableEffect(host) {
        host.setChatScreenVisible(true)
        onDispose { host.setChatScreenVisible(false) }
    }

    LaunchedEffect(target) {
        target?.let {
            host.chatNavigationState.openImPeer(it.first, it.second)
            activeImThreadName = it.second
            dragDropState.openImRecipient = it
            dragDropState.openConferenceId = null
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        }
    }
    LaunchedEffect(conferenceTarget) {
        conferenceTarget?.let {
            host.chatNavigationState.openConference(it.first)
            activeImThreadName = it.second
            dragDropState.openConferenceId = it.first
            dragDropState.openImRecipient = null
            host.subViews.select(ScreenSubViewRegistry.SCREEN_CHAT, "im")
        }
    }
    LaunchedEffect(groupTarget) {
        groupTarget?.let {
            host.chatNavigationState.openGroup(it.first, it.second)
            activeGroupThreadName = it.second
            dragDropState.openGroupId = it.first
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

    LaunchedEffect(chat, mutedIds, hideNearbyNames, hiddenSenderFallback) {
        val announceSender: (ChatEntry) -> String = { entry ->
            if (entry.kind == ChatKind.LOCAL || entry.kind == ChatKind.OBJECT_IM) {
                NearbyChatNamePolicy.displaySender(
                    name = entry.fromName,
                    senderId = entry.fromId,
                    selfId = host.session.selfId,
                    isObject = entry.kind == ChatKind.OBJECT_IM,
                    canShowNames = !hideNearbyNames,
                    localizedFallback = hiddenSenderFallback,
                )
            } else {
                entry.fromName.ifBlank { "Unknown" }
            }
        }
        if (coalescer.ingest(chat, mutedIds, senderDisplay = announceSender)) {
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
    var logsSheetInitialChannel by rememberSaveable { mutableStateOf(ChatLogStore.CHANNEL_ALL) }
    var logsSheetInitialQuery by rememberSaveable { mutableStateOf("") }
    fun openLogsSheet(
        channelKey: String = ChatLogStore.CHANNEL_ALL,
        query: String = "",
    ) {
        logsSheetInitialChannel = channelKey
        logsSheetInitialQuery = query
        showLogsSheet = true
    }
    val localSearchState = rememberPersistedTranscriptSearchState(
        store = host.chatNavigationState,
        conversationKey = ChatConversationKey.Local,
    )
    var showVoiceControlsSheet by rememberSaveable { mutableStateOf(false) }
    val pendingChatDropPayload by host.pendingChatDropPayload.collectAsState()
    val chatSnackbarHost = LocalSnackbarHostState.current
    val shareFailedMsg = stringResource(R.string.inventory_share_failed)
    val chatContext = LocalContext.current
    val incomingVoiceCall by host.session.incomingVoiceCall.collectAsState()
    val scope = rememberCoroutineScope()
    val micPermRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.VOICE,
    )

    LaunchedEffect(pendingChatDropPayload) {
        val queued = pendingChatDropPayload ?: return@LaunchedEffect
        host.pendingChatDropPayload.value = null
        dragDropState.executeChatDrop(
            payload = queued,
            host = host,
            isConnected = isConnected,
            activeSubView = activeSubView,
            chatContext = chatContext,
            chatSnackbarHost = chatSnackbarHost,
            scope = scope,
        )
    }

    val chatDropTarget = remember(
        host,
        isConnected,
        dragDropState.openImRecipient,
        dragDropState.openConferenceId,
        dragDropState.openGroupId,
        activeSubView,
        chatSnackbarHost,
        chatContext,
    ) {
        dragDropState.createDropTarget(
            host = host,
            isConnected = isConnected,
            activeSubView = activeSubView,
            chatContext = chatContext,
            chatSnackbarHost = chatSnackbarHost,
            scope = scope,
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .dragAndDropTarget(
                shouldStartDragAndDrop = InventoryDragPayload::hasInventoryMimeType,
                target = chatDropTarget,
            ),
    ) {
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
            val callActionState by host.voiceActionCoordinator.callState.collectAsState()
            val busyCallingLabel = stringResource(R.string.voice_action_busy_calling)
            val acceptCallFailedMsg = stringResource(R.string.voice_call_accept_failed)
            val declineCallFailedMsg = stringResource(R.string.voice_call_decline_failed)
            val pendingCall = incomingVoiceCall
            if (pendingCall != null) {
                IncomingVoiceCallBanner(
                    call = pendingCall,
                    onAccept = {
                        host.incomingCallRingtone.stop()
                        val acceptAction = {
                            val _ = host.voiceActionCoordinator.tryLaunch(
                                scope = scope,
                                group = VoiceActionGroup.CALL_SIGNALING,
                                runningLabel = busyCallingLabel,
                                scopeKey = "incoming",
                                formatFailure = { formatVoiceFailure(chatContext, it, acceptCallFailedMsg, isCallAction = true) },
                            ) {
                                host.session.acceptVoiceCallResult(pendingCall)
                            }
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
                        val _ = host.voiceActionCoordinator.tryLaunch(
                            scope = scope,
                            group = VoiceActionGroup.CALL_SIGNALING,
                            runningLabel = busyCallingLabel,
                            scopeKey = "incoming",
                            formatFailure = { formatVoiceFailure(chatContext, it, declineCallFailedMsg, isCallAction = true) },
                        ) {
                            host.session.declineVoiceCallResult(pendingCall)
                        }
                    },
                    isRinging = isIncomingCallRinging,
                    onSilence = {
                        host.silenceIncomingCallRingtone()
                    },
                    busy = callActionState.isBusy,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            LinkpointInlineStatusBanner(
                feedback = callActionState.feedbackForScope("incoming"),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                onDismiss = { host.voiceActionCoordinator.dismiss(VoiceActionGroup.CALL_SIGNALING, "incoming") },
                testTag = "chat_incoming_voice_call_feedback_banner",
            )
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
                        PresenceQuickStatusMenu(
                            host = host,
                            onOpenSettings = { showPresenceDialog = true },
                        )
                        Spacer(Modifier.weight(1f))
                        if (activeSubView == "local") {
                            val localAuto by host.chatTranslationLocalAuto.collectAsState()
                            val targetLang by host.chatTranslationTargetLanguage.collectAsState()
                            val detectedMap by host.chatTranslationController.conversationDetectedLanguages.collectAsState()
                            TranscriptSearchHeaderButton(
                                isOpen = localSearchState.isOpen,
                                onClick = { localSearchState.toggle() },
                                testTag = "local_chat_search_button",
                            )
                            AutoTranslateHeaderChip(
                                enabled = localAuto,
                                targetLanguage = targetLang,
                                detectedSourceLanguage = detectedMap[ChatTranslationController.LOCAL_CONVERSATION_ID],
                                onToggle = { host.setChatTranslationLocalAuto(!localAuto) },
                                testTag = "local_chat_auto_translate_chip",
                            )
                        }
                        ThemedHudChip(
                            label = stringResource(R.string.social_chat_logs_chip),
                            icon = Icons.Filled.History,
                            checked = showLogsSheet,
                            onClick = { openLogsSheet() },
                            modifier = Modifier.testTag("chat_open_logs_chip"),
                        )
                    }
                }
            }
            if (shouldShowChatVoiceBar(voiceState = voiceState, pttActive = voicePttActive)) {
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
                        searchState = localSearchState,
                        onOpenFullLog = { openLogsSheet() },
                        onSearchOlderLogs = { query -> openLogsSheet(ChatLogStore.CHANNEL_LOCAL, query) },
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
                        onOpenFullLog = { openLogsSheet() },
                        onSearchOlderLogs = { channelKey, query -> openLogsSheet(channelKey, query) },
                        onActiveImChanged = { activeImThreadName = it },
                        onActiveImRecipientChanged = { dragDropState.openImRecipient = it },
                        onActiveConferenceIdChanged = { dragDropState.openConferenceId = it },
                        onActiveConversationChanged = { host.setQuickReplyOpenConversation(it) },
                        onThreadOpenChanged = { isImOrConferenceThreadOpen = it },
                    )
                }

                else -> GroupsChat(
                    host = host,
                    groupTarget = groupTarget,
                    isConnected = isConnected,
                    onOpenFullLog = { openLogsSheet() },
                    onSearchOlderLogs = { channelKey, query -> openLogsSheet(channelKey, query) },
                    onActiveGroupChanged = { activeGroupThreadName = it },
                    onActiveGroupIdChanged = { dragDropState.openGroupId = it },
                    onActiveConversationChanged = { host.setQuickReplyOpenConversation(it) },
                    onThreadOpenChanged = { isGroupThreadOpen = it },
                    onSendIm = { id, name -> openDirectImThread(host, id, name) },
                )
            }
        }
        dragDropState.activeChatDropPreview?.let { preview ->
            CockpitDropZoneOverlay(
                accepted = preview !is ChatDropAction.Rejected,
                label = preview.label.asString(),
                icon = preview.overlayIcon(),
                testTag = "chat_drag_drop_overlay",
            )
        }
    }

    dragDropState.pendingShareConfirm?.let { shareAction ->
        ThemedDialog(
            title = if (shareAction.requiresNoCopyConfirm) {
                stringResource(R.string.inventory_share_nocopy_title)
            } else {
                stringResource(R.string.inventory_share_picker_title, LocaleFormatters.isolateBidi(shareAction.recipientName))
            },
            onDismissRequest = { dragDropState.pendingShareConfirm = null },
            modifier = Modifier.testTag("chat_drop_share_confirm_dialog"),
            confirmButton = {
                ThemedButton(
                    onClick = {
                        dragDropState.pendingShareConfirm = null
                        // Re-check live RLVa state at confirm time: a share
                        // restriction arriving while this dialog was up
                        // blocks the send, with the same reason the drop
                        // evaluation would have shown.
                        if (CockpitDropRouter.isShareBlockedByRlva(
                                rlvaEnabled = host.rlvaEnabled.value,
                                rlvaAllowsShare = host.session.rlva.canShare(shareAction.recipientId),
                            )
                        ) {
                            dragDropState.showChatDropFeedback(
                                message = CockpitDropRouter.RLVA_SHARE_RESTRICTED_REASON.asString(chatContext),
                                chatSnackbarHost = chatSnackbarHost,
                                scope = scope,
                            )
                        } else {
                            val outcome = CockpitDropRouter.executeConfirmedShare(
                                successMessage = shareAction.label.asString(chatContext),
                                shareFailedMessage = shareFailedMsg,
                            ) {
                                host.session.shareInventoryItem(
                                    shareAction.item.id,
                                    shareAction.recipientId,
                                    shareAction.recipientName,
                                )
                            }
                            host.reportInventoryShareFeedback(
                                recipientId = shareAction.recipientId,
                                message = outcome.message,
                                isError = outcome.isError,
                            )
                            dragDropState.showChatDropFeedback(
                                message = outcome.message,
                                chatSnackbarHost = chatSnackbarHost,
                                scope = scope,
                            )
                        }
                    },
                    modifier = Modifier.testTag("chat_drop_share_confirm_button"),
                ) {
                    Text(
                        if (shareAction.requiresNoCopyConfirm) {
                            stringResource(R.string.inventory_share_nocopy_confirm)
                        } else {
                            stringResource(R.string.inventory_share_action_short)
                        },
                    )
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { dragDropState.pendingShareConfirm = null },
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        ) {
            Text(
                text = if (shareAction.requiresNoCopyConfirm) {
                    stringResource(
                        R.string.inventory_share_nocopy_body,
                        LocaleFormatters.isolateBidi(shareAction.item.name),
                        LocaleFormatters.isolateBidi(shareAction.recipientName),
                    )
                } else {
                    shareAction.label.asString()
                },
                style = MaterialTheme.typography.bodyMedium,
            )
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
            initialChannelKey = logsSheetInitialChannel,
            initialQuery = logsSheetInitialQuery,
        )
    }
    if (showVoiceControlsSheet) {
        val voiceSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { showVoiceControlsSheet = false },
            paneTitleText = stringResource(R.string.social_voice_title),
            sheetState = voiceSheetState,
            delegateHeaderFocus = true,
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
    val isConference = deepLink?.destination == NotificationDestination.CONFERENCE_CHAT
    val targetPair = remember(deepLink) {
        val targetId = deepLink?.targetId ?: return@remember null
        targetId to (deepLink.displayName?.takeIf { it.isNotBlank() } ?: "—")
    }
    val headerTitle = deepLink?.displayName?.takeIf { it.isNotBlank() }?.let { LocaleFormatters.isolateBidi(it) }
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
                    target = if (isConference) null else targetPair,
                    conferenceTarget = if (isConference) targetPair else null,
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
    searchState: TranscriptSearchState,
    onOpenFullLog: () -> Unit,
    onSearchOlderLogs: (query: String) -> Unit,
) {
    val mutedIds by host.session.mutedIds.collectAsState()
    val chatLogsEnabled by host.chatLogsEnabled.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val hideNearbyNames = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canShowNames()
    }
    val hiddenSenderFallback = stringResource(R.string.social_people_radar_legend_resident)
    val chatAnnounceLabels = chatAnnouncementLabels()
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
    val persistedList = rememberPersistedChatListState(host.chatNavigationState, ChatConversationKey.Local)
    val listState = persistedList.listState
    val transcriptMessages = remember(lines, hideNearbyNames, hiddenSenderFallback, chatAnnounceLabels) {
        lines.map {
            it.toTranscriptMessage(
                hideNames = hideNearbyNames,
                localizedFallback = hiddenSenderFallback,
                selfId = host.session.selfId,
                labels = chatAnnounceLabels,
            )
        }
    }
    val searchMatches = rememberTranscriptSearchMatchesForMessages(
        messages = transcriptMessages,
        translationStates = translationStates,
        mutedIds = mutedIds,
        resolveContactSet = { id, isBlocked -> ContactSets.resolve(contactSetState, id, isBlocked) },
        searchState = searchState,
        listState = listState,
    )
    val activeSearchMatch = searchMatches.getOrNull(searchState.activeMatchIndex)
    Column(
        Modifier
            .fillMaxSize()
            .transcriptSearchKeyShortcuts(
                isOpen = searchState.isOpen,
                onOpen = { searchState.open() },
                onClose = { searchState.close() },
            ),
    ) {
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
        InlineTranscriptSearchBar(
            visible = searchState.isOpen,
            query = searchState.query,
            onQueryChange = searchState::updateQuery,
            activeMatchIndex = searchState.activeMatchIndex,
            totalMatches = searchMatches.size,
            onPrevious = { searchState.previousMatch(searchMatches.size) },
            onNext = { searchState.nextMatch(searchMatches.size) },
            onClose = { searchState.close() },
            worldInput = host.worldInput,
            testTagPrefix = "local_chat",
            showSearchOlderLogs = chatLogsEnabled,
            onSearchOlderLogs = { onSearchOlderLogs(searchState.query) },
        )
        TranscriptList(
            messages = transcriptMessages,
            emptyMessage = stringResource(R.string.social_chat_transcript_empty),
            clipboardLabel = stringResource(R.string.chat_link_clipboard_message_label),
            rowTestTagPrefix = "chat_message_row_",
            modifier = Modifier.weight(1f),
            listState = listState,
            initialAtBottom = persistedList.initialAtBottom,
            searchQuery = if (searchState.isOpen) searchState.query else "",
            activeSearchMatch = activeSearchMatch,
            searchPausedAutoScroll = searchState.isOpen,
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
            resolveAgentName = { if (hideNearbyNames) null else host.session.knownName(it) },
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
        val activeChannel = resolveActiveChatChannel(text)
        val activeChannelLabel = resolveWorldChatChannelLabel(text, range)
        val activeInputDescription = resolveWorldChatInputDescription(text, range)
        Composer(
            host = host,
            text = text,
            onText = {
                host.chatDrafts.setDraft(ChatDraftKey.Local, it)
                commandError = null
            },
            hint = when (range) {
                LocalChatRange.SAY -> stringResource(R.string.chat_composer_hint_say)
                LocalChatRange.SHOUT -> stringResource(R.string.chat_composer_hint_shout)
                LocalChatRange.WHISPER -> stringResource(R.string.chat_composer_hint_whisper)
            },
            accessibilityLabel = activeInputDescription,
            errorMessage = commandError,
            onFocusChange = { focused ->
                inputFocused = focused
                host.worldInput.textInputFocused = focused
            },
            dictationKey = ChatDraftKey.Local,
            isLocalChat = true,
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
                val rangeLabel = stringResource(range.shortLabelRes)
                val nextRangeLabel = stringResource(nextRange.shortLabelRes)
                val rangeSwitchCd = stringResource(R.string.social_chat_range_switch_cd, rangeLabel, nextRangeLabel)
                val isNonZeroChannel = activeChannel != 0
                val channelBg = if (isNonZeroChannel) cs.primaryContainer else cs.surfaceContainerHighest
                val channelFg = if (isNonZeroChannel) cs.onPrimaryContainer else cs.onSurfaceVariant
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = pillShape,
                        color = pillBg,
                        border = BorderStroke(layout.borderWidth, pillBorder),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(pillShape)
                            .audioClickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.social_chat_switch_range_action, nextRangeLabel),
                                onClick = { range = range.next() },
                            )
                            .semantics {
                                contentDescription = rangeSwitchCd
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
                                text = rangeLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (range != LocalChatRange.SAY) FontWeight.Bold else FontWeight.Medium,
                                color = pillFg,
                                maxLines = 1,
                            )
                        }
                    }
                    ThemedSurface(
                        role = ThemedSurfaceRole.BADGE,
                        containerColor = channelBg,
                        contentColor = channelFg,
                        useDefaultBorder = false,
                        modifier = Modifier
                            .widthIn(max = 60.dp)
                            .semantics(mergeDescendants = true) {}
                            .testTag("local_chat_channel_label"),
                    ) {
                        Text(
                            text = activeChannelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isNonZeroChannel) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
            },
        ) { outgoingText ->
            host.session.setLocalChatTyping(false)
            val payload = if (
                replyTranslateEnabled &&
                (outgoingText == text || outgoingPreview.sourceText == outgoingText.trim()) &&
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
                        recordSentAndClearDraft(host, ChatDraftKey.Local, outgoingText)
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
                    recordSentAndClearDraft(host, ChatDraftKey.Local, outgoingText)
                }

                is SlashCommandDispatchResult.Status -> {
                    slashErrorAnnouncement = ""
                    slashStatusAnnouncement = result.message
                    commandError = null
                    recordSentAndClearDraft(host, ChatDraftKey.Local, outgoingText)
                }

                is SlashCommandDispatchResult.Error -> {
                    slashErrorAnnouncement = result.message
                    commandError = result.message
                    if (result.clearInput) host.chatSentHistory.record(ChatDraftKey.Local, outgoingText)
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
    onSearchOlderLogs: ((channelKey: String, query: String) -> Unit)? = null,
    onActiveImChanged: ((String?) -> Unit)? = null,
    onActiveConversationChanged: ((String?) -> Unit)? = null,
    onActiveImRecipientChanged: ((Pair<UUID, String>?) -> Unit)? = null,
    onActiveConferenceIdChanged: ((UUID?) -> Unit)? = null,
    onThreadOpenChanged: ((Boolean) -> Unit)? = null,
) {
    val mutedIds by host.session.mutedIds.collectAsState()
    val chatLogsEnabled by host.chatLogsEnabled.collectAsState()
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
    val chatNavState by host.chatNavigationState.state.collectAsState()
    val openId = chatNavState.activeImPeer?.peerId
    val openName = chatNavState.activeImPeer?.peerName.orEmpty()
    val openConferenceId = chatNavState.activeConferenceId
    var endedConferenceId by remember(conferenceTarget) { mutableStateOf<UUID?>(null) }
    var showComposeSheet by remember { mutableStateOf(false) }
    val imInboxSearchQuery = chatNavState.imInboxSearchQuery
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
            endedConferenceId = null
            host.chatNavigationState.openImPeer(it.first, it.second)
            host.imTarget.value = null
        }
    }
    LaunchedEffect(conferenceTarget) {
        conferenceTarget?.let { (confId, _) ->
            if (conferenceSessions.containsKey(confId)) {
                endedConferenceId = null
                host.chatNavigationState.openConference(confId)
            } else {
                endedConferenceId = confId
                host.chatNavigationState.clearActiveImOrConference()
            }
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
    LaunchedEffect(
        openId,
        openName,
        openConferenceId,
        onActiveImRecipientChanged,
        onActiveConferenceIdChanged,
    ) {
        val activeRecipient = if (openConferenceId == null && openId != null) {
            openId to openName.ifBlank { "Resident" }
        } else {
            null
        }
        onActiveImRecipientChanged?.invoke(activeRecipient)
        onActiveConferenceIdChanged?.invoke(openConferenceId)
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
            ?: openConferenceId?.let { BackgroundNotificationManager.conferenceChatKey(it) }
        onActiveConversationChanged?.invoke(activeKey)
    }
    DisposableEffect(onActiveConversationChanged) {
        onDispose { onActiveConversationChanged?.invoke(null) }
    }
    LaunchedEffect(openConferenceId, clearNotificationOnOpen) {
        openConferenceId?.let { confId ->
            if (clearNotificationOnOpen) {
                host.backgroundNotifications.clearConferenceChat(confId)
            }
            host.session.markConferenceRead(confId)
        }
    }
    LaunchedEffect(openConferenceId, conferenceSessions, conferenceTarget) {
        val cid = openConferenceId
        val endedId = endedConferenceId
        if (cid != null && !conferenceSessions.containsKey(cid)) {
            if (conferenceTarget?.first == cid) {
                endedConferenceId = cid
            }
            host.chatNavigationState.clearActiveConferenceIf(cid)
        } else if (endedId != null && conferenceSessions.containsKey(endedId)) {
            endedConferenceId = null
            host.chatNavigationState.openConference(endedId)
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
        host.dismissedImThreads.reopen(peerId)
        host.chatNavigationState.openImPeer(peerId, peerName)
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
        host.chatNavigationState.clearActiveImPeerIf(peerId)
        host.chatNavigationState.clearTranscriptSearch(ChatConversationKey.Im(peerId))
        host.chatNavigationState.clearScrollAnchor(ChatConversationKey.Im(peerId))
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

    // Visible-IM announcer (mirror c704): identity-bound to the open
    // partner. Switching or closing replaces the coalescer, dropping
    // any pending burst and re-baselining scrollback silently; keeping
    // the same thread preserves the pending burst. The conference
    // announcer below is bound the same way to the open conference.
    val chatAnnounceLabels = chatAnnouncementLabels()
    val imCoalescer = remember(id, chatAnnounceLabels) { ChatAnnouncementCoalescer(labels = chatAnnounceLabels) }
    var imLiveAnnouncement by remember(id) { mutableStateOf("") }
    var imPendingVersion by remember(id) { mutableIntStateOf(0) }
    val imSessionKey = if (id != null) {
        me?.let { app.linkpoint.core.net.Messages.imSessionId(it, id) }
    } else {
        null
    }
    val openImLines = imsBySession[imSessionKey].orEmpty()

    LaunchedEffect(openImLines, mutedIds, imCoalescer) {
        if (id != null && imCoalescer.ingest(openImLines, mutedIds)) {
            val immediate = imCoalescer.flush(System.currentTimeMillis())
            if (immediate != null) {
                imLiveAnnouncement = immediate
            } else {
                imPendingVersion++
            }
        }
    }

    LaunchedEffect(imPendingVersion, imCoalescer) {
        if (imCoalescer.hasPending) {
            val waitMs = imCoalescer.remainingDelayMs(System.currentTimeMillis())
            if (waitMs > 0L) delay(waitMs)
            imCoalescer.flush(System.currentTimeMillis(), force = true)?.let {
                imLiveAnnouncement = it
            }
        }
    }

    val confCoalescer = remember(activeConfId, chatAnnounceLabels) { ChatAnnouncementCoalescer(labels = chatAnnounceLabels) }
    var confLiveAnnouncement by remember(activeConfId) { mutableStateOf("") }
    var confPendingVersion by remember(activeConfId) { mutableIntStateOf(0) }
    val openConferenceLines = activeConfId?.let { conferenceChat[it] }.orEmpty()
    val openConferenceTitle = activeConfId?.let { conferenceSessions[it]?.title }

    LaunchedEffect(openConferenceLines, mutedIds, confCoalescer) {
        val titles = if (activeConfId != null && !openConferenceTitle.isNullOrBlank()) {
            mapOf(activeConfId to openConferenceTitle)
        } else {
            emptyMap()
        }
        if (activeConfId != null && confCoalescer.ingestConferenceChat(openConferenceLines, titles, mutedIds)) {
            val immediate = confCoalescer.flush(System.currentTimeMillis())
            if (immediate != null) {
                confLiveAnnouncement = immediate
            } else {
                confPendingVersion++
            }
        }
    }

    LaunchedEffect(confPendingVersion, confCoalescer) {
        if (confCoalescer.hasPending) {
            val waitMs = confCoalescer.remainingDelayMs(System.currentTimeMillis())
            if (waitMs > 0L) delay(waitMs)
            confCoalescer.flush(System.currentTimeMillis(), force = true)?.let {
                confLiveAnnouncement = it
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (imLiveAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(imLiveAnnouncement)
                    .testTag("im_chat_live_region"),
            )
        }
        if (confLiveAnnouncement.isNotBlank()) {
            Box(
                modifier = Modifier
                    .size(1.dp)
                    .linkpointPoliteStatus(confLiveAnnouncement)
                    .testTag("conference_chat_live_region"),
            )
        }
        // In-thread switcher strip (mirror c703): the same strip also
        // renders inside an open IM/conference when more than one entry
        // exists, so switching never requires returning to the list.
        // The chips look may hide the list strip, never in-thread
        // navigation; a lone open thread hides the strip.
        val switcherTotalEntries = sortedConferences.size + threads.size
        val switcherInThread = id != null || activeConfId != null
        if (imSwitcherStripVisible(switcherTotalEntries, switcherInThread, look.look.chips)) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val partitioned = partitionImSwitcherIndices(
                    totalCount = switcherTotalEntries,
                    activeIndex = imSwitcherActiveIndex(
                        conferenceIds = sortedConferences.map { it.sessionId },
                        threadPeerIds = threads.map { it.peerId },
                        openConferenceId = activeConfId,
                        openPeerId = id,
                    ),
                )
                ThemedFlowActionRow(
                    modifier = Modifier
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("im_thread_switcher_strip"),
                ) {
                    for (entryIndex in partitioned.inline) {
                        if (entryIndex < sortedConferences.size) {
                            val conf = sortedConferences[entryIndex]
                            ThemedHudChip(
                                label = conf.title,
                                icon = Icons.Filled.Groups,
                                selected = conf.sessionId == activeConfId,
                                role = Role.Tab,
                                onClick = { host.chatNavigationState.openConference(conf.sessionId) },
                                modifier = Modifier.testTag("conference_thread_chip_${conf.sessionId}"),
                            )
                        } else {
                            val thread = threads[entryIndex - sortedConferences.size]
                            ThemedHudChip(
                                label = if (thread.hasPendingLure) {
                                    stringResource(R.string.social_chat_im_chip_pending_tp, LocaleFormatters.isolateBidi(thread.peerName))
                                } else {
                                    thread.peerName
                                },
                                selected = thread.peerId == id,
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
                                            contentDescription = stringResource(R.string.chat_im_close_thread_cd, LocaleFormatters.isolateBidi(thread.peerName)),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("im_thread_chip_${thread.peerId}"),
                            )
                        }
                    }
                    if (partitioned.overflow.isNotEmpty()) {
                        val overflowActions = partitioned.overflow.map { entryIndex ->
                            if (entryIndex < sortedConferences.size) {
                                val conf = sortedConferences[entryIndex]
                                OverflowMenuAction(
                                    label = conf.title,
                                    icon = Icons.Filled.Groups,
                                    testTag = "conference_thread_overflow_${conf.sessionId}",
                                    onClick = { host.chatNavigationState.openConference(conf.sessionId) },
                                )
                            } else {
                                val thread = threads[entryIndex - sortedConferences.size]
                                OverflowMenuAction(
                                    label = imThreadOverflowLabel(thread.peerName, thread.hasPendingLure),
                                    testTag = "im_thread_overflow_${thread.peerId}",
                                    onClick = { openImThread(thread.peerId, thread.peerName) },
                                )
                            }
                        }
                        ThemedOverflowActionMenu(
                            actions = overflowActions,
                            contentDescription = stringResource(
                                R.string.chat_im_switcher_more_cd,
                                overflowActions.size,
                            ),
                            triggerTestTag = "im_thread_switcher_overflow_button",
                            menuTestTag = "im_thread_switcher_overflow_menu",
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
                    onBack = { host.chatNavigationState.clearActiveImOrConference() },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    ConferenceConversationView(
                        host = host,
                        conference = activeConf,
                        entries = conferenceChat[activeConfId].orEmpty(),
                        mutedIds = mutedIds,
                        knownNames = knownNames,
                        onBack = { host.chatNavigationState.clearActiveConference() },
                        onLeave = {
                            host.session.leaveConferenceSession(activeConfId)
                            host.chatDrafts.clear(ChatDraftKey.Conference(activeConfId))
                            host.chatNavigationState.clearActiveConference()
                            host.chatNavigationState.clearTranscriptSearch(ChatConversationKey.Conference(activeConfId))
                            host.chatNavigationState.clearScrollAnchor(ChatConversationKey.Conference(activeConfId))
                        },
                        onOpenFullLog = onOpenFullLog,
                        onSearchOlderLogs = onSearchOlderLogs?.let { handoff ->
                            { query -> handoff(ChatLogStore.CHANNEL_ALL, query) }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                return
            }
        }

        if (id == null) {
            if (endedConferenceId != null) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LinkpointStateBlock(
                        message = stringResource(R.string.chat_conference_session_ended),
                        actionLabel = stringResource(R.string.chat_im_inbox_heading),
                        onAction = { endedConferenceId = null },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("conference_session_ended_state"),
                    )
                }
                return
            }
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
                ImInboxFilterBar(
                    query = imInboxSearchQuery,
                    onQueryChange = host.chatNavigationState::setImInboxSearchQuery,
                    worldInput = host.worldInput,
                    modifier = Modifier.then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier),
                )
                val filteredConferenceInvites = remember(conferenceInvites, imInboxSearchQuery) {
                    conferenceInvites.filter { matchesConferenceInviteInboxQuery(imInboxSearchQuery, it) }
                }
                val filteredConferences = remember(sortedConferences, conferenceChat, knownNames, imInboxSearchQuery) {
                    sortedConferences.filter { conf ->
                        val preview = conferenceChat[conf.sessionId]?.lastOrNull()?.let { "${it.fromName}: ${it.text}" }
                        matchesConferenceInboxQuery(imInboxSearchQuery, conf, knownNames, preview)
                    }
                }
                val filteredThreads = remember(threads, imsBySession, me, knownNames, friends, imInboxSearchQuery) {
                    threads.filter { thread ->
                        val sessionKey = me?.let { app.linkpoint.core.net.Messages.imSessionId(it, thread.peerId) } ?: thread.peerId
                        val displayName = resolveImThreadTitle(imsBySession[sessionKey].orEmpty(), thread.peerId, knownNames, friends)
                            .takeUnless { it == "—" } ?: thread.peerName
                        matchesImInboxQuery(imInboxSearchQuery, displayName, thread.peerName, thread.preview)
                    }
                }
                if (imInboxSearchQuery.isNotBlank() &&
                    filteredConferenceInvites.isEmpty() &&
                    filteredConferences.isEmpty() &&
                    filteredThreads.isEmpty()
                ) {
                    ImInboxEmptyFilterState(
                        query = imInboxSearchQuery,
                        onReset = { host.chatNavigationState.setImInboxSearchQuery("") },
                        modifier = Modifier.weight(1f),
                    )
                    return
                }
                LazyColumn(
                    modifier = Modifier
                        .then(look.measure?.let { Modifier.widthIn(max = it) } ?: Modifier)
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("im_inbox_list"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(look.listSpacing),
                ) {
                    items(filteredConferenceInvites, key = { "conf_invite_${it.id}" }) { invite ->
                        ConferenceInvitationBanner(
                            invite = invite,
                            onJoin = {
                                host.session.acceptConferenceInvitation(invite)
                                host.chatNavigationState.openConference(invite.sessionId)
                            },
                            onDecline = {
                                host.session.declineConferenceInvitation(invite)
                            },
                        )
                    }
                    items(filteredConferences, key = { "conf_${it.sessionId}" }) { conf ->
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
                                host.chatNavigationState.openConference(conf.sessionId)
                            },
                            contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: SafeListItem applies densityTokens row padding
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
                    items(filteredThreads, key = { it.peerId }) { thread ->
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
                            contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: SafeListItem applies densityTokens row padding
                        ) {
                            SafeListItem(
                                containerColor = Color.Transparent,
                                headlineContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = if (blocked) {
                                                stringResource(R.string.social_chat_peer_blocked_label, LocaleFormatters.isolateBidi(displayName))
                                            } else {
                                                displayName
                                            },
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
                                        text = thread.preview.ifBlank {
                                            stringResource(R.string.social_chat_tap_to_open_conversation)
                                        },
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
                                            contentDescription = stringResource(R.string.chat_im_close_thread_cd, LocaleFormatters.isolateBidi(displayName)),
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
        val imSearchState = rememberPersistedTranscriptSearchState(host.chatNavigationState, ChatConversationKey.Im(id))
        val persistedImList = rememberPersistedChatListState(host.chatNavigationState, ChatConversationKey.Im(id))
        val imListState = persistedImList.listState
        PredictiveBackContentHost(
            enabled = true,
            onBack = { host.chatNavigationState.clearActiveImOrConference() },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .transcriptSearchKeyShortcuts(
                        isOpen = imSearchState.isOpen,
                        onOpen = { imSearchState.open() },
                        onClose = { imSearchState.close() },
                    ),
            ) {
                val sid = me?.let { app.linkpoint.core.net.Messages.imSessionId(it, id) }
                val imSessionKey = sid ?: id
                val lines = imsBySession[imSessionKey].orEmpty()
                val imAiThreadKey = app.linkpoint.viewer.chat.ChatIntelligenceController.imThreadKey(id.toString())
                ImUnreadCaptureEffect(host, imSessionKey, id, openName, unreadIms[imSessionKey] ?: 0, lines)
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
                val imCallScopeKey = "im:$id"
                val imCallController = rememberChatVoiceCallController(
                    host = host,
                    scopeKey = imCallScopeKey,
                    sessionId = sid,
                    label = openName,
                    isGroupCall = false,
                    targetAgentId = id,
                )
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

                var showImOverflowMenu by remember(id) { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ThemedIconButton(
                        onClick = { host.chatNavigationState.clearActiveImPeer() },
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
                    TranscriptSearchHeaderButton(
                        isOpen = imSearchState.isOpen,
                        onClick = { imSearchState.toggle() },
                        testTag = "im_search_button",
                    )
                    if (id != me && sid != null) {
                        ChatVoiceCallIconButton(
                            controller = imCallController,
                            label = openName,
                            testTag = "im_voice_call_button",
                        )
                    }
                    ThemedIconButton(
                        onClick = { host.openProfile(id, openName) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("im_open_profile_button"),
                    ) {
                        Icon(Icons.Filled.Person, contentDescription = stringResource(R.string.chat_open_profile_cd))
                    }
                    ImHeaderOverflowMenu(
                        host = host,
                        imAiThreadKey = imAiThreadKey,
                        expanded = showImOverflowMenu,
                        onExpandedChange = { showImOverflowMenu = it },
                        imAutoTranslate = imAutoTranslate,
                        detectedSourceLang = detectedSourceLang,
                        targetLang = targetLang,
                        onToggleAutoTranslate = { host.toggleChatTranslationThreadAuto(imConversationId) },
                        onOpenFullLog = onOpenFullLog,
                        openName = openName,
                        onCloseThread = { closeImThread(id) },
                        showBlockAction = id != me,
                        isConnected = isConnected,
                        blocked = blocked,
                        onToggleBlock = {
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
                    )
                }
                ChatVoiceCallFeedbackBanner(
                    controller = imCallController,
                    canRetry = sid != null,
                    testTag = "im_voice_call_feedback_banner",
                )
                LinkpointInlineStatusBanner(
                    feedback = imShareFeedback,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    onDismiss = { imShareFeedback = AsyncActionFeedback.Idle },
                    testTag = "im_share_feedback_banner",
                )
                val serverDmSyncEnabled by host.serverDmHistorySyncEnabled.collectAsState()
                val serverDmHasMore by host.session.serverDmHasMore.collectAsState()
                val serverDmLoadingPeers by host.session.serverDmLoadingPeers.collectAsState()
                val hasMoreServerHistory = serverDmSyncEnabled && (serverDmHasMore[id] == true)
                val loadingServerHistory = id in serverDmLoadingPeers
                LaunchedEffect(id, isConnected, serverDmSyncEnabled) {
                    if (isConnected && serverDmSyncEnabled) {
                        host.session.ensureServerDmThreadLoaded(id)
                    }
                }
                if (hasMoreServerHistory || loadingServerHistory) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        ThemedButton(
                            onClick = { host.session.requestOlderServerDmPage(id) },
                            enabled = isConnected && !loadingServerHistory,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("im_load_older_history_button"),
                        ) {
                            Text(
                                text = if (loadingServerHistory) {
                                    stringResource(R.string.social_chat_loading_older_messages)
                                } else {
                                    stringResource(R.string.social_chat_load_older_messages)
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                val queuedMessages by host.outboundChatQueue.pendingMessages.collectAsState()
                val peerQueued = remember(queuedMessages, id) {
                    queuedMessages.filter { (it.target as? OutboundChatTarget.PrivateIm)?.peerId == id }
                }
                val keywordAlertConfig by host.keywordAlertConfig.collectAsState()
                val keywordMatcher = remember(keywordAlertConfig, host.session.selfName) {
                    KeywordAlertMatcher.compile(keywordAlertConfig, host.session.selfName)
                }
                val keywordAlertStyle = resolveKeywordAlertStyle(keywordAlertConfig.highlightStyle)
                ChatThreadDigestHeader(host = host, threadKey = imAiThreadKey)
                val transcriptMessages = remember(lines, chatAnnounceLabels) {
                    lines.map { it.toTranscriptMessage(labels = chatAnnounceLabels) }
                }
                val imSearchMatches = rememberTranscriptSearchMatchesForMessages(
                    messages = transcriptMessages,
                    translationStates = translationStates,
                    mutedIds = mutedIds,
                    resolveContactSet = { senderId, isBlocked -> host.resolveContactSet(senderId, isBlocked) },
                    searchState = imSearchState,
                    listState = imListState,
                )
                val activeImSearchMatch = imSearchMatches.getOrNull(imSearchState.activeMatchIndex)
                InlineTranscriptSearchBar(
                    visible = imSearchState.isOpen,
                    query = imSearchState.query,
                    onQueryChange = imSearchState::updateQuery,
                    activeMatchIndex = imSearchState.activeMatchIndex,
                    totalMatches = imSearchMatches.size,
                    onPrevious = { imSearchState.previousMatch(imSearchMatches.size) },
                    onNext = { imSearchState.nextMatch(imSearchMatches.size) },
                    onClose = { imSearchState.close() },
                    worldInput = host.worldInput,
                    testTagPrefix = "im",
                    showSearchOlderLogs = chatLogsEnabled && onSearchOlderLogs != null,
                    onSearchOlderLogs = onSearchOlderLogs?.let { handoff ->
                        { handoff("im_${sid ?: id}", imSearchState.query) }
                    },
                )
                TranscriptList(
                    messages = transcriptMessages,
                    emptyMessage = stringResource(R.string.social_chat_transcript_empty),
                    clipboardLabel = stringResource(R.string.chat_link_clipboard_message_label),
                    rowTestTagPrefix = "chat_message_row_",
                    modifier = Modifier.weight(1f),
                    conversationKey = id,
                    listState = imListState,
                    initialAtBottom = persistedImList.initialAtBottom,
                    searchQuery = if (imSearchState.isOpen) imSearchState.query else "",
                    activeSearchMatch = activeImSearchMatch,
                    searchPausedAutoScroll = imSearchState.isOpen,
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
                        text = stringResource(R.string.social_chat_is_typing, LocaleFormatters.isolateBidi(openName)),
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
                    hint = stringResource(R.string.chat_message_hint, LocaleFormatters.isolateBidi(openName)),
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
                                        LocaleFormatters.isolateBidi(openName),
                                    ),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    replyTranslateEnabled = replyTranslateEnabled,
                    onToggleReplyTranslate = { replyTranslateEnabled = !replyTranslateEnabled },
                    smartReplyBanner = { ImSmartReplyBanner(host, id, openName, lines, blocked, imDraftKey, disconnectedMsg) { imError = it } },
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
                    val payload = resolveTranslatedOutgoingPayload(outgoingText, text, replyTranslateEnabled, outgoingPreview)
                    if (host.canQueueOutboundChat()) {
                        val enqueued = host.enqueuePrivateIm(peerId = id, text = payload, peerName = openName)
                        if (enqueued != null) {
                            imError = null
                            recordSentAndClearDraft(host, imDraftKey, outgoingText)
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
                        recordSentAndClearDraft(host, imDraftKey, outgoingText)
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
        subtitle = stringResource(R.string.chat_conference_invite_from, LocaleFormatters.isolateBidi(invite.fromName.ifBlank { "—" })),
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

@Composable
private fun imThreadOverflowLabel(peerName: String, hasPendingLure: Boolean): String = if (hasPendingLure) stringResource(R.string.social_chat_im_chip_pending_tp, peerName) else peerName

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
    onSearchOlderLogs: ((query: String) -> Unit)? = null,
) {
    val chatDrafts by host.chatDrafts.drafts.collectAsState()
    val chatLogsEnabled by host.chatLogsEnabled.collectAsState()
    val confContactSetState by host.contactSetState.collectAsState()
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
    val conferenceConversationKey = ChatConversationKey.Conference(conference.sessionId)
    val persistedList = rememberPersistedChatListState(host.chatNavigationState, conferenceConversationKey)
    val listState = persistedList.listState
    val confSearchState = rememberPersistedTranscriptSearchState(host.chatNavigationState, conferenceConversationKey)
    val reducedMotion = rememberReducedMotionEnabled()
    val confSearchableItems = remember(visibleEntries, confContactSetState, mutedIds) {
        visibleEntries.mapIndexed { idx, line ->
            val senderId = line.fromId
            val isMuted = senderId != null && senderId in mutedIds
            val resolvedSenderSet = if (!line.outgoing && senderId != null) {
                ContactSets.resolve(confContactSetState, senderId, isBlocked = isMuted)
            } else {
                null
            }
            val senderLabel = resolvedSenderSet?.displayName(line.fromName) ?: line.fromName
            SearchableTranscriptItem(
                messageIndex = idx,
                messageId = line.id,
                senderHeader = senderLabel,
                displayBody = line.text,
            )
        }
    }
    val confSearchMatches = remember(confSearchableItems, confSearchState.query, confSearchState.isOpen) {
        if (confSearchState.isOpen) {
            computeTranscriptSearchMatches(confSearchableItems, confSearchState.query)
        } else {
            emptyList()
        }
    }
    LaunchedEffect(confSearchState.isOpen, confSearchState.query, confSearchMatches) {
        confSearchState.syncMatches(confSearchMatches)
    }
    val activeConfSearchMatch = confSearchMatches.getOrNull(confSearchState.activeMatchIndex)
    LaunchedEffect(confSearchState.isOpen, confSearchState.navigationRevision, activeConfSearchMatch?.messageIndex) {
        val targetIndex = activeConfSearchMatch?.messageIndex ?: return@LaunchedEffect
        if (confSearchState.isOpen && targetIndex in visibleEntries.indices) {
            if (reducedMotion) {
                listState.scrollToItem(targetIndex)
            } else {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }
    val scrollItems = remember(visibleEntries) {
        visibleEntries.map { TranscriptScrollItem(id = it.id, isOutgoing = it.outgoing) }
    }
    val autoScroll = rememberTranscriptAutoScrollState(
        listState = listState,
        items = scrollItems,
        conversationKey = conference.sessionId,
        paused = confSearchState.isOpen,
        initialAtBottom = persistedList.initialAtBottom,
    )

    var showConferenceOverflowMenu by remember(conference.sessionId) { mutableStateOf(false) }
    var conferenceError by remember(conference.sessionId) { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .transcriptSearchKeyShortcuts(
                isOpen = confSearchState.isOpen,
                onOpen = { confSearchState.open() },
                onClose = { confSearchState.close() },
            )
            .testTag("conference_session_view"),
    ) {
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
            TranscriptSearchHeaderButton(
                isOpen = confSearchState.isOpen,
                onClick = { confSearchState.toggle() },
                testTag = "conference_search_button",
            )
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
                ThemedDropdownMenu(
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
        InlineTranscriptSearchBar(
            visible = confSearchState.isOpen,
            query = confSearchState.query,
            onQueryChange = confSearchState::updateQuery,
            activeMatchIndex = confSearchState.activeMatchIndex,
            totalMatches = confSearchMatches.size,
            onPrevious = { confSearchState.previousMatch(confSearchMatches.size) },
            onNext = { confSearchState.nextMatch(confSearchMatches.size) },
            onClose = { confSearchState.close() },
            worldInput = host.worldInput,
            testTagPrefix = "conference",
            showSearchOlderLogs = chatLogsEnabled && onSearchOlderLogs != null,
            onSearchOlderLogs = onSearchOlderLogs?.let { handoff ->
                { handoff(confSearchState.query) }
            },
        )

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
                        val confMutedIds by host.session.mutedIds.collectAsState()
                        val lineSenderId = line.fromId
                        val lineIsMuted = lineSenderId != null && lineSenderId in confMutedIds
                        val resolvedSenderSet = if (!line.outgoing && lineSenderId != null) {
                            ContactSets.resolve(confContactSetState, lineSenderId, isBlocked = lineIsMuted)
                        } else {
                            null
                        }
                        val senderLabel = resolvedSenderSet?.displayName(line.fromName) ?: line.fromName
                        val activeConfSearchQuery = if (confSearchState.isOpen) confSearchState.query else ""
                        val isActiveSearchMessage = activeConfSearchMatch != null && activeConfSearchMatch.messageId == line.id
                        val activeSenderOccurrence = if (
                            isActiveSearchMessage && activeConfSearchMatch.field == TranscriptSearchField.SENDER
                        ) {
                            activeConfSearchMatch.occurrenceIndex
                        } else {
                            null
                        }
                        val activeBodyOccurrence = if (
                            isActiveSearchMessage && activeConfSearchMatch.field == TranscriptSearchField.BODY
                        ) {
                            activeConfSearchMatch.occurrenceIndex
                        } else {
                            null
                        }
                        val isKeywordMatch = remember(line.id, line.text, line.outgoing, keywordMatcher) {
                            !line.outgoing && keywordMatcher.matches(line.text, KeywordAlertScope.PRIVATE_IM)
                        }
                        val confCs = MaterialTheme.colorScheme
                        val cardSurface = when {
                            isKeywordMatch -> keywordAlertStyle.bubbleSurface

                            line.outgoing -> confCs.primaryContainer

                            else -> LocalLinkpointLook.current.cardSurface.takeIf { it != Color.Transparent }
                                ?: confCs.surface
                        }
                        val senderTint = if (!lineIsMuted && resolvedSenderSet?.colorArgb != null) {
                            rememberContrastSafeContactColor(
                                colorArgb = resolvedSenderSet.colorArgb!!,
                                surface = cardSurface,
                            )
                        } else {
                            confCs.primary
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
                                line.outgoing -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
                                else -> null
                            },
                            border = when {
                                isActiveSearchMessage -> BorderStroke(2.dp, confCs.secondary)
                                isKeywordMatch -> BorderStroke(1.dp, keywordAlertStyle.bubbleBorder)
                                else -> null
                            },
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = buildSearchHighlightedText(
                                            text = senderLabel,
                                            searchQuery = activeConfSearchQuery,
                                            activeOccurrenceIndex = activeSenderOccurrence,
                                        ),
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
                                    searchQuery = activeConfSearchQuery,
                                    activeSearchOccurrenceIndex = activeBodyOccurrence,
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
            hint = stringResource(R.string.chat_message_hint, LocaleFormatters.isolateBidi(conference.title)),
            errorMessage = conferenceError,
            onFocusChange = { host.worldInput.textInputFocused = it },
            dictationKey = conferenceDraftKey,
            canAutoSend = true,
            onDictationError = { conferenceError = it },
        ) { outgoingText ->
            host.session.sendConferenceChat(conference.sessionId, outgoingText)
            recordSentAndClearDraft(host, conferenceDraftKey, outgoingText)
            conferenceError = null
        }
    }

    if (showRoster) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
        val defaultLocale = Locale.getDefault()
        val participants = remember(conference.participantIds, conference.participantNames, knownNames, activeLocaleTags, defaultLocale) {
            conference.participantIds
                .map { pid ->
                    val resolved = conference.participantNames[pid]?.takeIf { it.isNotBlank() && it != "—" }
                        ?: knownNames[pid]?.takeIf { it.isNotBlank() }
                        ?: "—"
                    pid to resolved
                }
                .sortedWith(
                    compareBy<Pair<UUID, String>, String>(LocaleFormatters.stringComparator(locale = defaultLocale)) { it.second }
                        .thenBy { it.first },
                )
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
                                .audioClickable(role = Role.Button) {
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
    onSearchOlderLogs: ((channelKey: String, query: String) -> Unit)? = null,
    onActiveGroupChanged: ((String?) -> Unit)? = null,
    onActiveConversationChanged: ((String?) -> Unit)? = null,
    onActiveGroupIdChanged: ((UUID?) -> Unit)? = null,
    onThreadOpenChanged: ((Boolean) -> Unit)? = null,
    onSendIm: ((id: UUID, name: String) -> Unit)? = null,
) {
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val chatLogsEnabled by host.chatLogsEnabled.collectAsState()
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

    val chatAnnounceLabels = chatAnnouncementLabels()
    val residentFallback = stringResource(R.string.social_people_radar_legend_resident)
    val groupCoalescer = remember(chatAnnounceLabels) { ChatAnnouncementCoalescer(labels = chatAnnounceLabels) }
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

    val chatNavState by host.chatNavigationState.state.collectAsState()
    val openGroupId = chatNavState.activeGroup?.groupId
    val openGroupName = chatNavState.activeGroup?.groupName.orEmpty()

    LaunchedEffect(groupTarget) {
        groupTarget?.let { (gid, gname) ->
            host.chatNavigationState.openGroup(gid, gname)
            host.groupTarget.value = null
        }
    }
    LaunchedEffect(openGroupId, openGroupName) {
        val label = if (openGroupId != null) openGroupName.takeIf { it.isNotBlank() } else null
        onActiveGroupChanged?.invoke(label)
    }
    LaunchedEffect(openGroupId, onActiveGroupIdChanged) {
        onActiveGroupIdChanged?.invoke(openGroupId)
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
    DisposableEffect(onActiveConversationChanged) {
        onDispose { onActiveConversationChanged?.invoke(null) }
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

    val groupSearchQuery = chatNavState.groupSearchQuery
    val groupSortMode = chatNavState.groupSortMode

    val groupsLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val groupsDefaultLocale = Locale.getDefault()
    val displayedGroups = remember(
        allGroups,
        groupSearchQuery,
        groupSortMode,
        activeSessions,
        groupChat,
        groupNotices,
        unreadGroups,
        unreadGroupNotices,
        groupsLocaleTags,
        groupsDefaultLocale,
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
            locale = groupsDefaultLocale,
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
        if (imSwitcherStripVisible(totalEntries = displayedGroups.size, inThread = gid != null, chipsLook = look.look.chips)) {
            GroupThreadSwitcherStrip(
                displayedGroups = displayedGroups,
                openGroupId = openGroupId,
                activeSessions = activeSessions,
                unreadGroups = unreadGroups,
                unreadGroupNotices = unreadGroupNotices,
                onSelectGroup = { g ->
                    host.chatNavigationState.openGroup(g.id, g.name)
                },
            )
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
                onQueryChange = host.chatNavigationState::setGroupSearchQuery,
                sortMode = groupSortMode,
                onSortModeChange = host.chatNavigationState::setGroupSortMode,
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
                        onReset = { host.chatNavigationState.setGroupSearchQuery("") },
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
                            onClick = { host.chatNavigationState.openGroup(g.id, g.name) },
                            contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: SafeListItem applies densityTokens row padding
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
                                                ThemedSurface(
                                                    role = ThemedSurfaceRole.BADGE,
                                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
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
                                                ThemedSurface(
                                                    role = ThemedSurfaceRole.BADGE,
                                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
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
            onBack = { host.chatNavigationState.clearActiveGroup() },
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
                val lines = groupChat[gid].orEmpty()
                val groupAiThreadKey = app.linkpoint.viewer.chat.ChatIntelligenceController.groupThreadKey(gid.toString())
                GroupUnreadCaptureEffect(host, gid, resolvedGroupName, unreadGroups[gid] ?: 0, lines)
                LaunchedEffect(gid, isConnected) {
                    if (isConnected) {
                        val _ = runConnectedSessionAction(host.session) {
                            host.session.startGroupSession(gid)
                        }
                    }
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
                val groupCallController = rememberChatVoiceCallController(
                    host = host,
                    scopeKey = "group:$gid",
                    sessionId = gid,
                    label = resolvedGroupName,
                    isGroupCall = true,
                )

                var showGroupOverflowMenu by remember(gid) { mutableStateOf(false) }
                var showGroupMuteMenu by remember(gid) { mutableStateOf(false) }
                val activeSilenceRule = groupSilenceState.activeRuleFor(gid, silenceClockMs)
                val groupSearchState = rememberPersistedTranscriptSearchState(host.chatNavigationState, ChatConversationKey.Group(gid))
                val persistedGroupList = rememberPersistedChatListState(host.chatNavigationState, ChatConversationKey.Group(gid))
                val groupListState = persistedGroupList.listState
                val transcriptMessages = remember(lines, chatAnnounceLabels, residentFallback) {
                    lines.map {
                        it.toTranscriptMessage(
                            labels = chatAnnounceLabels,
                            residentFallback = residentFallback,
                        )
                    }
                }
                val groupSearchMatches = rememberTranscriptSearchMatchesForMessages(
                    messages = transcriptMessages,
                    translationStates = translationStates,
                    mutedIds = mutedIds,
                    resolveContactSet = { senderId, isBlocked -> host.resolveContactSet(senderId, isBlocked) },
                    searchState = groupSearchState,
                    listState = groupListState,
                )
                val activeGroupSearchMatch = groupSearchMatches.getOrNull(groupSearchState.activeMatchIndex)

                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .transcriptSearchKeyShortcuts(
                            isOpen = groupSearchState.isOpen,
                            onOpen = { groupSearchState.open() },
                            onClose = { groupSearchState.close() },
                        )
                        .testTag("group_session_view"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ThemedIconButton(
                            onClick = { host.chatNavigationState.clearActiveGroup() },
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
                        GroupHeaderRosterToggle(
                            groupId = gid,
                            rostersFlow = host.session.groupSessionRosters,
                            isOpen = showRoster,
                            onToggle = { showRoster = !showRoster },
                        )
                        TranscriptSearchHeaderButton(
                            isOpen = groupSearchState.isOpen,
                            onClick = { groupSearchState.toggle() },
                            testTag = "group_search_button",
                        )
                        ChatVoiceCallIconButton(
                            controller = groupCallController,
                            label = resolvedGroupName,
                            testTag = "group_voice_call_button",
                        )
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
                            ThemedDropdownMenu(
                                expanded = showGroupOverflowMenu,
                                onDismissRequest = { showGroupOverflowMenu = false },
                                modifier = Modifier.testTag("group_header_more_menu"),
                            ) {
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
                                    selected = groupAutoTranslate,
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
                                    selected = showNotices,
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
                                ChatAiOptOutMenuItem(host, groupAiThreadKey, { showGroupOverflowMenu = false }, "group_overflow_ai_optout_item")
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
                                                host.chatNavigationState.clearActiveGroup()
                                                host.chatNavigationState.clearTranscriptSearch(ChatConversationKey.Group(gid))
                                                host.chatNavigationState.clearScrollAnchor(ChatConversationKey.Group(gid))
                                            }
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("group_session_leave_button"),
                                    )
                                }
                            }
                            GroupMuteOptionsMenu(
                                expanded = showGroupMuteMenu,
                                onDismiss = { showGroupMuteMenu = false },
                                hasActiveRule = activeSilenceRule != null,
                                onUnmute = { host.unmuteGroup(gid) },
                                onSilence = { duration -> host.silenceGroup(gid, duration) },
                            )
                        }
                    }
                    ChatVoiceCallFeedbackBanner(
                        controller = groupCallController,
                        canRetry = isConnected,
                        testTag = "group_voice_call_feedback_banner",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ChatThreadDigestHeader(host = host, threadKey = groupAiThreadKey)
                    InlineTranscriptSearchBar(
                        visible = groupSearchState.isOpen,
                        query = groupSearchState.query,
                        onQueryChange = groupSearchState::updateQuery,
                        activeMatchIndex = groupSearchState.activeMatchIndex,
                        totalMatches = groupSearchMatches.size,
                        onPrevious = { groupSearchState.previousMatch(groupSearchMatches.size) },
                        onNext = { groupSearchState.nextMatch(groupSearchMatches.size) },
                        onClose = { groupSearchState.close() },
                        worldInput = host.worldInput,
                        testTagPrefix = "group",
                        showSearchOlderLogs = chatLogsEnabled && onSearchOlderLogs != null,
                        onSearchOlderLogs = onSearchOlderLogs?.let { handoff ->
                            { handoff("group_$gid", groupSearchState.query) }
                        },
                    )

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
                                    text = stringResource(R.string.social_chat_no_notices_received_in_during, LocaleFormatters.isolateBidi(resolvedGroupName)),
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
                        val transcriptPane: @Composable (Modifier) -> Unit = { mod ->
                            TranscriptList(
                                messages = transcriptMessages,
                                emptyMessage = stringResource(R.string.social_chat_group_session_joined_empty),
                                clipboardLabel = stringResource(R.string.chat_clipboard_label_group_message),
                                rowTestTagPrefix = "group_message_row_",
                                modifier = mod,
                                conversationKey = gid,
                                listState = groupListState,
                                initialAtBottom = persistedGroupList.initialAtBottom,
                                searchQuery = if (groupSearchState.isOpen) groupSearchState.query else "",
                                activeSearchMatch = activeGroupSearchMatch,
                                searchPausedAutoScroll = groupSearchState.isOpen,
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
                                    paneTitleText = stringResource(R.string.social_chat_group_roster),
                                    sheetState = sheetState,
                                    delegateHeaderFocus = true,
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
                        hint = stringResource(R.string.chat_message_hint, LocaleFormatters.isolateBidi(resolvedGroupName)),
                        errorMessage = groupError,
                        onFocusChange = { host.worldInput.textInputFocused = it },
                        dictationKey = groupDraftKey,
                        canAutoSend = isConnected || host.canQueueOutboundChat(),
                        onDictationError = { groupError = it },
                        replyTranslateEnabled = replyTranslateEnabled,
                        onToggleReplyTranslate = { replyTranslateEnabled = !replyTranslateEnabled },
                        smartReplyBanner = { GroupSmartReplyBanner(host, gid, resolvedGroupName, lines, groupDraftKey, disconnectedMsg) { groupError = it } },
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
                        val payload = resolveTranslatedOutgoingPayload(outgoingText, text, replyTranslateEnabled, outgoingPreview)
                        if (host.canQueueOutboundChat()) {
                            val enqueued = host.enqueueGroupChat(groupId = gid, text = payload, groupName = resolvedGroupName)
                            if (enqueued != null) {
                                groupError = null
                                recordSentAndClearDraft(host, groupDraftKey, outgoingText)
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
                            recordSentAndClearDraft(host, groupDraftKey, outgoingText)
                        }
                    }
                }
            }
        }
    }
}

private fun recordSentAndClearDraft(
    host: ViewerHost,
    key: ChatDraftKey,
    outgoingText: String,
) {
    host.chatSentHistory.record(key, outgoingText)
    host.chatDrafts.clear(key)
}

private fun resolveTranslatedOutgoingPayload(
    outgoingText: String,
    currentDraftText: String,
    replyTranslateEnabled: Boolean,
    outgoingPreview: OutgoingTranslationPreviewState,
): String = if (
    replyTranslateEnabled &&
    (outgoingText == currentDraftText || outgoingPreview.sourceText == outgoingText.trim()) &&
    !outgoingPreview.isExcluded &&
    !outgoingPreview.translatedText.isNullOrBlank()
) {
    outgoingPreview.translatedText
} else {
    outgoingText
}

@Composable
private fun GroupThreadSwitcherStrip(
    displayedGroups: List<GroupInfo>,
    openGroupId: UUID?,
    activeSessions: Set<UUID>,
    unreadGroups: Map<UUID, Int>,
    unreadGroupNotices: Map<UUID, Int>,
    onSelectGroup: (GroupInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        val activeGroupIndex = openGroupId?.let { activeId ->
            displayedGroups.indexOfFirst { it.id == activeId }.takeIf { it >= 0 }
        }
        val partitionedGroups = partitionImSwitcherIndices(
            totalCount = displayedGroups.size,
            activeIndex = activeGroupIndex,
        )
        ThemedFlowActionRow(
            modifier = Modifier
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag("group_thread_switcher_strip"),
        ) {
            for (groupIndex in partitionedGroups.inline) {
                val g = displayedGroups[groupIndex]
                val unreadCount = (unreadGroups[g.id] ?: 0) + (unreadGroupNotices[g.id] ?: 0)
                val unreadCd = if (unreadCount > 0) {
                    pluralStringResource(R.plurals.notif_unread_messages_count, unreadCount, unreadCount)
                } else {
                    null
                }
                ThemedHudChip(
                    label = g.name.ifBlank { "—" },
                    icon = if (g.id in activeSessions) Icons.Filled.Groups else null,
                    selected = g.id == openGroupId,
                    role = Role.Tab,
                    onClick = { onSelectGroup(g) },
                    trailingContent = if (unreadCount > 0) {
                        {
                            LinkpointBadge(
                                count = unreadCount,
                                contentDescription = unreadCd,
                                tag = "group_thread_chip_unread_${g.id}",
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("group_thread_chip_${g.id}"),
                )
            }
            if (partitionedGroups.overflow.isNotEmpty()) {
                val overflowActions = partitionedGroups.overflow.map { groupIndex ->
                    val g = displayedGroups[groupIndex]
                    val unreadCount = (unreadGroups[g.id] ?: 0) + (unreadGroupNotices[g.id] ?: 0)
                    val baseName = g.name.ifBlank { "—" }
                    val badgeLabel = formatBadgeCount(unreadCount)
                    val overflowLabel = if (badgeLabel != null) {
                        "${LocaleFormatters.isolateBidi(baseName)} ($badgeLabel)"
                    } else {
                        baseName
                    }
                    OverflowMenuAction(
                        label = overflowLabel,
                        icon = if (g.id in activeSessions) Icons.Filled.Groups else null,
                        testTag = "group_thread_overflow_${g.id}",
                        onClick = { onSelectGroup(g) },
                    )
                }
                ThemedOverflowActionMenu(
                    actions = overflowActions,
                    contentDescription = stringResource(
                        R.string.chat_group_switcher_more_cd,
                        overflowActions.size,
                    ),
                    triggerTestTag = "group_thread_switcher_overflow_button",
                    menuTestTag = "group_thread_switcher_overflow_menu",
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
private fun GroupHeaderRosterToggle(
    groupId: UUID,
    rostersFlow: StateFlow<Map<UUID, Map<UUID, GroupSessionParticipant>>>,
    isOpen: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val groupRosters by rostersFlow.collectAsState()
    val liveParticipantCount = groupRosters[groupId]?.size ?: 0
    val countBadgeText = formatBadgeCount(liveParticipantCount)
    val toggleContentDescription = if (liveParticipantCount > 0) {
        pluralStringResource(
            R.plurals.social_chat_group_roster_toggle_cd,
            liveParticipantCount,
            liveParticipantCount,
        )
    } else {
        stringResource(R.string.social_chat_roster)
    }
    val toggleStateDescription = stringResource(
        if (isOpen) R.string.a11y_state_expanded else R.string.a11y_state_collapsed,
    )
    ThemedHudChip(
        label = stringResource(R.string.social_chat_roster),
        icon = Icons.Filled.Groups,
        selected = isOpen,
        role = Role.Button,
        contentDescription = toggleContentDescription,
        stateDescription = toggleStateDescription,
        onClick = onToggle,
        trailingContent = if (countBadgeText != null) {
            {
                ThemedSurface(
                    role = ThemedSurfaceRole.BADGE,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = countBadgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                            .testTag("group_roster_count_badge"),
                    )
                }
            }
        } else {
            null
        },
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag("group_roster_toggle"),
    )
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
    val defaultLocale = Locale.getDefault()
    val rosterParticipants = remember(
        lines,
        friends,
        nearby,
        contacts,
        mutedIds,
        selfId,
        liveParticipants,
        knownNames,
        defaultLocale,
    ) {
        buildGroupRosterParticipants(
            lines = lines,
            friends = friends,
            nearby = nearby,
            contacts = contacts,
            mutedIds = mutedIds,
            selfId = selfId,
            liveParticipants = liveParticipants,
            knownNames = knownNames,
            locale = defaultLocale,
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
    val namesHidden: Boolean = false,
)

internal fun ChatEntry.toTranscriptMessage(
    hideNames: Boolean = false,
    localizedFallback: String = "Resident",
    selfId: UUID? = null,
    labels: ChatAnnouncementLabels = ChatAnnouncementLabels(),
): TranscriptMessage {
    val sanitizedSenderId =
        if (kind == ChatKind.SYSTEM) {
            null
        } else {
            fromId?.takeUnless { it == app.linkpoint.core.net.Messages.NULL_UUID }
        }
    val isObject = kind == ChatKind.OBJECT_IM
    val displaySender = NearbyChatNamePolicy.displaySender(
        name = fromName,
        senderId = sanitizedSenderId,
        selfId = selfId,
        isObject = isObject,
        canShowNames = !hideNames || kind == ChatKind.SYSTEM,
        localizedFallback = localizedFallback,
    )
    val senderHeader = AccessibleControlsDefaults.formatChatSenderHeader(
        fromName = displaySender,
        outgoing = outgoing,
        labels = labels,
    )
    return TranscriptMessage(
        id = id,
        timestampMs = timestampMs,
        outgoing = outgoing,
        senderHeader = senderHeader,
        bodyText = AccessibleControlsDefaults.formatChatBodyText(this, labels),
        senderId = sanitizedSenderId,
        actionSenderName = displaySender,
        isObject = isObject,
        isHistorical = isHistorical,
        isSystem = kind == ChatKind.SYSTEM,
        namesHidden = hideNames && kind != ChatKind.SYSTEM && !isObject &&
            sanitizedSenderId != selfId,
    )
}

internal fun GroupChatEntry.toTranscriptMessage(
    labels: ChatAnnouncementLabels = ChatAnnouncementLabels(),
    residentFallback: String = "Resident",
): TranscriptMessage {
    val trimmedSender = fromName.trim()
    return TranscriptMessage(
        id = id,
        timestampMs = timestampMs,
        outgoing = outgoing,
        senderHeader = AccessibleControlsDefaults.formatChatSenderHeader(
            fromName = fromName,
            outgoing = outgoing,
            labels = labels,
        ),
        bodyText = text,
        senderId = fromId?.takeUnless { it == app.linkpoint.core.net.Messages.NULL_UUID },
        actionSenderName = trimmedSender.ifBlank {
            if (outgoing) labels.youSender else residentFallback
        },
        isObject = false,
        isHistorical = isHistorical,
    )
}

internal fun ConferenceChatEntry.toTranscriptMessage(
    labels: ChatAnnouncementLabels = ChatAnnouncementLabels(),
    residentFallback: String = "Resident",
): TranscriptMessage {
    val trimmedSender = fromName.trim()
    return TranscriptMessage(
        id = id,
        timestampMs = timestampMs,
        outgoing = outgoing,
        senderHeader = AccessibleControlsDefaults.formatChatSenderHeader(
            fromName = fromName,
            outgoing = outgoing,
            labels = labels,
        ),
        bodyText = text,
        senderId = fromId?.takeUnless { it == app.linkpoint.core.net.Messages.NULL_UUID },
        actionSenderName = trimmedSender.ifBlank {
            if (outgoing) labels.youSender else residentFallback
        },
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

@Composable
private fun rememberTranscriptSearchMatchesForMessages(
    messages: List<TranscriptMessage>,
    translationStates: Map<Long, MessageTranslationState>,
    mutedIds: Set<UUID>,
    resolveContactSet: ((id: UUID, isBlocked: Boolean) -> ResolvedContactSetInfo)?,
    searchState: TranscriptSearchState,
    listState: LazyListState,
): List<TranscriptSearchMatch> {
    val reducedMotion = rememberReducedMotionEnabled()
    val searchableItems = remember(messages, translationStates, mutedIds, resolveContactSet) {
        messages.mapIndexed { idx, msg ->
            val senderId = msg.senderId
            val isMuted = senderId != null && senderId in mutedIds
            val senderSetInfo = if (!msg.outgoing && !msg.isObject && !msg.isSystem && senderId != null) {
                resolveContactSet?.invoke(senderId, isMuted)
            } else {
                null
            }
            val effectiveSenderHeader = if (msg.namesHidden) {
                msg.senderHeader
            } else {
                senderSetInfo?.alias?.takeIf { it.isNotBlank() } ?: msg.senderHeader
            }
            val translatedEntry = translationStates[msg.id] as? MessageTranslationState.Translated
            val displayBody = if (translatedEntry != null && !translatedEntry.showingOriginal) {
                translatedEntry.translatedText
            } else {
                msg.bodyText
            }
            SearchableTranscriptItem(
                messageIndex = idx,
                messageId = msg.id,
                senderHeader = effectiveSenderHeader,
                displayBody = displayBody,
            )
        }
    }
    val matches = remember(searchableItems, searchState.query, searchState.isOpen) {
        if (searchState.isOpen) {
            computeTranscriptSearchMatches(searchableItems, searchState.query)
        } else {
            emptyList()
        }
    }
    LaunchedEffect(searchState.isOpen, searchState.query, matches) {
        searchState.syncMatches(matches)
    }
    val activeMatch = matches.getOrNull(searchState.activeMatchIndex)
    LaunchedEffect(searchState.isOpen, searchState.navigationRevision, activeMatch?.messageIndex) {
        val targetIndex = activeMatch?.messageIndex ?: return@LaunchedEffect
        if (searchState.isOpen && targetIndex in messages.indices) {
            if (reducedMotion) {
                listState.scrollToItem(targetIndex)
            } else {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }
    return matches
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
    initialAtBottom: Boolean = true,
    searchQuery: String = "",
    activeSearchMatch: TranscriptSearchMatch? = null,
    searchPausedAutoScroll: Boolean = false,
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
        paused = searchPausedAutoScroll,
        initialAtBottom = initialAtBottom,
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
                val effectiveSenderHeader = if (msg.namesHidden) {
                    msg.senderHeader
                } else {
                    senderSetInfo?.alias?.takeIf { it.isNotBlank() } ?: msg.senderHeader
                }
                val senderColor = when {
                    !isMuted && !msg.isHistorical && senderSetInfo?.colorArgb != null -> {
                        rememberContrastSafeContactColor(
                            colorArgb = senderSetInfo.colorArgb!!,
                            surface = cs.background,
                        )
                    }

                    msg.isHistorical && msg.outgoing -> cs.onSurfaceVariant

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
                val isActiveSearchMessage = activeSearchMatch != null && activeSearchMatch.messageId == msg.id
                val activeSenderOccurrence = if (
                    isActiveSearchMessage && activeSearchMatch.field == TranscriptSearchField.SENDER
                ) {
                    activeSearchMatch.occurrenceIndex
                } else {
                    null
                }
                val activeBodyOccurrence = if (
                    isActiveSearchMessage && activeSearchMatch.field == TranscriptSearchField.BODY
                ) {
                    activeSearchMatch.occurrenceIndex
                } else {
                    null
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
                            text = buildSearchHighlightedText(
                                text = effectiveSenderHeader,
                                searchQuery = searchQuery,
                                activeOccurrenceIndex = activeSenderOccurrence,
                            ),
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
                    val bubbleLook = LocalLinkpointLook.current
                    ThemedSurface(
                        role = ThemedSurfaceRole.CARD,
                        containerColor = bubbleBg,
                        border = BorderStroke(
                            width = if (isActiveSearchMessage) {
                                bubbleLook.controlBorderWidth.coerceAtLeast(2.dp)
                            } else {
                                bubbleLook.controlBorderWidth.coerceAtLeast(1.dp)
                            },
                            color = if (isActiveSearchMessage) cs.secondary else bubbleBorder,
                        ),
                        modifier = Modifier
                            .then(if (msg.outgoing) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
                            .clip(bubbleLook.cardShape)
                            .semantics {
                                if (isKeywordMatch) {
                                    stateDescription = keywordAlertStateA11y
                                }
                            }
                            .audioCombinedClickable(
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
                                    text = buildSearchHighlightedText(
                                        text = msg.bodyText,
                                        searchQuery = searchQuery,
                                        activeOccurrenceIndex = activeBodyOccurrence,
                                    ),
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
                                    searchQuery = searchQuery,
                                    activeSearchOccurrenceIndex = activeBodyOccurrence,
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
    val bubbleBg = if (isFailed) cs.subtleContainerTint(ContainerTone.ERROR) else lp.warn.copy(alpha = 0.12f)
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
        val queuedLook = LocalLinkpointLook.current
        ThemedSurface(
            role = ThemedSurfaceRole.CARD,
            containerColor = bubbleBg,
            border = BorderStroke(queuedLook.controlBorderWidth.coerceAtLeast(1.dp), bubbleBorder),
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
    accessibilityLabel: String = hint,
    errorMessage: String? = null,
    onFocusChange: (Boolean) -> Unit = {},
    dictationKey: Any = Unit,
    isLocalChat: Boolean = false,
    canAutoSend: Boolean = true,
    onDictationError: ((String) -> Unit)? = null,
    leadingControl: (@Composable () -> Unit)? = null,
    replyTranslateEnabled: Boolean = false,
    onToggleReplyTranslate: (() -> Unit)? = null,
    smartReplyBanner: (@Composable () -> Unit)? = null,
    previewBanner: (@Composable () -> Unit)? = null,
    onSend: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val performHaptic = rememberHapticPerformer()
    val autoSendDictatedChat by host.autoSendDictatedChat.collectAsState()
    val autoReplace = rememberChatAutoReplaceController(
        host = host,
        text = text,
        onTextChange = onText,
        isLocalChat = isLocalChat,
        resetKey = dictationKey,
    )
    val composerAssist = rememberChatComposerAssistController(
        host = host,
        threadKey = (dictationKey as? ChatDraftKey) ?: ChatDraftKey.Local,
        autoReplace = autoReplace,
    )
    val testHooks = LocalComposerDictationTestHooks.current
    val speechRecognitionAvailable = remember(context, testHooks) {
        testHooks?.isAvailable ?: AndroidSpeechRecognizerClient.isRecognitionAvailable(context)
    }
    val dictationController = remember(
        context,
        host.session.voice,
        host.spokenReadout,
        host.audioFocusCoordinator,
        host.systemAudioPolicyGate,
        testHooks,
    ) {
        testHooks?.controllerFactory?.invoke()
            ?: ChatVoiceDictationController(
                context = context,
                voiceController = host.session.voice,
                onListeningStateChanged = host.spokenReadout::onDictationStateChanged,
                audioFocusCoordinator = host.audioFocusCoordinator,
                systemAudioPolicyGate = host.systemAudioPolicyGate,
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
        val expanded = autoReplace.expandForSend(outgoingText)
        autoReplace.resetTransientState()
        onSend(expanded)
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
                        val expanded = autoReplace.expandForSend(merged)
                        autoReplace.resetTransientState()
                        onSend(expanded)
                    } else {
                        performHaptic(HapticEffect.CONFIRM)
                    }
                }
            }

            is DictationState.Error -> {
                if (ds.sequence != lastHandledDictationSeq) {
                    lastHandledDictationSeq = ds.sequence
                    performHaptic(HapticEffect.REJECT)
                    onDictationError?.invoke(ds.message.asString(context))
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
                ThemedSurface(
                    role = ThemedSurfaceRole.TILE,
                    containerColor = cs.primaryContainer,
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
            ChatAutoReplaceUndoBanner(
                edit = autoReplace.pendingUndo,
                onUndo = autoReplace.onUndo,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            smartReplyBanner?.invoke()
            previewBanner?.invoke()
            ChatComposerAssistStrip(
                controller = composerAssist,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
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
                    value = autoReplace.fieldValue,
                    onValueChange = composerAssist.onFieldValueChange,
                    placeholder = {
                        Text(
                            text = hint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    accessibilityLabel = accessibilityLabel,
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
                        .onPreviewKeyEvent(composerAssist.handlePreviewKeyEvent)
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
                        playInteractionSound = false,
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
                        checked = replyTranslateEnabled,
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
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_composer_send_cd))
                }
            }
        }
    }
}

internal const val IM_THREAD_SWITCHER_MAX_INLINE = 6

/**
 * Whether the IM/conference switcher strip renders: on the list it
 * follows the chips look; inside an open thread it is navigation and
 * shows whenever another entry exists to switch to.
 */
internal fun imSwitcherStripVisible(
    totalEntries: Int,
    inThread: Boolean,
    chipsLook: Boolean,
): Boolean = totalEntries > 0 && if (inThread) totalEntries > 1 else chipsLook

/**
 * Index of the open entry in the switcher strip's combined
 * conferences-then-threads ordering, or null on the list / when the
 * open entry is no longer present.
 */
internal fun imSwitcherActiveIndex(
    conferenceIds: List<UUID>,
    threadPeerIds: List<UUID>,
    openConferenceId: UUID?,
    openPeerId: UUID?,
): Int? {
    if (openConferenceId != null) {
        return conferenceIds.indexOf(openConferenceId).takeIf { it >= 0 }
    }
    if (openPeerId != null) {
        return threadPeerIds.indexOf(openPeerId).takeIf { it >= 0 }
            ?.plus(conferenceIds.size)
    }
    return null
}

internal data class PartitionedSwitcherIndices(
    val inline: List<Int>,
    val overflow: List<Int>,
)

/**
 * Splits dynamic conversation switcher indices into inline wrapping chips (capped at [maxInline]
 * so the strip stays compact) and overflow entries for [ThemedOverflowActionMenu], always keeping
 * [activeIndex] visible inline when present.
 */
internal fun partitionImSwitcherIndices(
    totalCount: Int,
    activeIndex: Int?,
    maxInline: Int = IM_THREAD_SWITCHER_MAX_INLINE,
): PartitionedSwitcherIndices {
    if (totalCount <= 0) {
        return PartitionedSwitcherIndices(inline = emptyList(), overflow = emptyList())
    }
    val allIndices = (0 until totalCount).toList()
    if (maxInline <= 0 || totalCount <= maxInline) {
        return PartitionedSwitcherIndices(inline = allIndices, overflow = emptyList())
    }
    val inline = allIndices.take(maxInline).toMutableList()
    if (activeIndex != null && activeIndex in maxInline until totalCount) {
        inline[maxInline - 1] = activeIndex
    }
    val inlineSet = inline.toSet()
    val overflow = allIndices.filterNot { it in inlineSet }
    return PartitionedSwitcherIndices(inline = inline, overflow = overflow)
}

private class ChatDragDropState {
    var openImRecipient by mutableStateOf<Pair<UUID, String>?>(null)
    var openConferenceId by mutableStateOf<UUID?>(null)
    var openGroupId by mutableStateOf<UUID?>(null)
    var activeChatDropPreview by mutableStateOf<ChatDropAction?>(null)
    var pendingShareConfirm by mutableStateOf<ChatDropAction.ShareItemWithImRecipient?>(null)

    fun activeChatDraftKey(activeSubView: String): ChatDraftKey = CockpitDropRouter.resolveActiveChatDraftKey(
        activeSubView = activeSubView,
        openImRecipient = openImRecipient,
        openConferenceId = openConferenceId,
        openGroupId = openGroupId,
    )

    fun evaluateChatDrop(
        payload: InventoryDragPayload,
        host: ViewerHost,
        isConnected: Boolean,
        activeSubView: String,
        chatContext: Context,
    ): ChatDropAction {
        val activeImRecipient = CockpitDropRouter.resolveActiveImRecipientForDrop(
            activeSubView = activeSubView,
            openImRecipient = openImRecipient,
            openConferenceId = openConferenceId,
        )
        return CockpitDropRouter.resolveChatDropAction(
            payload = payload,
            inv = host.session.inventory.value,
            isConnected = isConnected,
            activeImRecipient = activeImRecipient,
            selfId = host.session.selfId,
            rlvaEnabled = host.rlvaEnabled.value,
            rlvaAllowsShare = host.session.rlva.canShare(activeImRecipient?.first),
        )
    }

    fun showChatDropFeedback(
        message: String,
        chatSnackbarHost: SnackbarHostState?,
        scope: CoroutineScope,
    ) {
        if (chatSnackbarHost != null) {
            scope.launch {
                val _ = chatSnackbarHost.showSnackbar(message)
            }
        }
    }

    fun executeChatDrop(
        payload: InventoryDragPayload,
        host: ViewerHost,
        isConnected: Boolean,
        activeSubView: String,
        chatContext: Context,
        chatSnackbarHost: SnackbarHostState?,
        scope: CoroutineScope,
    ) {
        when (val action = evaluateChatDrop(payload, host, isConnected, activeSubView, chatContext)) {
            is ChatDropAction.InsertLandmarkSlurl -> {
                val draftKey = activeChatDraftKey(activeSubView)
                val item = action.item
                scope.launch {
                    val hint = LandmarkAssetParser.parseLocationHint(item.name, item.description)
                    val slurl = if (hint != null) {
                        MapTiles.formatSlurl(
                            hint.regionName,
                            hint.localX.toInt(),
                            hint.localY.toInt(),
                            hint.localZ.toInt(),
                        )
                    } else {
                        val assetId = host.session.resolveLandmarkAssetId(item)
                        val resolved = if (assetId != null) {
                            try {
                                val parsed = host.session.fetchLandmarkAsset(assetId)
                                val gx = parsed?.gridX
                                val gy = parsed?.gridY
                                if (parsed != null && gx != null && gy != null) {
                                    val regionName = host.session.resolveRegionNameByGridCoords(
                                        gx,
                                        gy,
                                    )?.trim()
                                    if (!regionName.isNullOrEmpty()) {
                                        MapTiles.formatSlurl(
                                            regionName,
                                            parsed.localX.toInt(),
                                            parsed.localY.toInt(),
                                            parsed.localZ.toInt(),
                                        )
                                    } else {
                                        null
                                    }
                                } else {
                                    null
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        } else {
                            null
                        }
                        resolved ?: item.name
                    }
                    val currentDraft = host.chatDrafts.drafts.value[draftKey].orEmpty()
                    host.chatDrafts.setDraft(draftKey, CockpitDropRouter.appendSlurlToDraft(currentDraft, slurl))
                    showChatDropFeedback(action.label.asString(chatContext), chatSnackbarHost, scope)
                }
            }

            is ChatDropAction.ShareItemWithImRecipient -> {
                pendingShareConfirm = action
            }

            is ChatDropAction.Rejected -> {
                showChatDropFeedback(action.reason.asString(chatContext), chatSnackbarHost, scope)
            }
        }
    }

    fun createDropTarget(
        host: ViewerHost,
        isConnected: Boolean,
        activeSubView: String,
        chatContext: Context,
        chatSnackbarHost: SnackbarHostState?,
        scope: CoroutineScope,
    ): DragAndDropTarget = object : DragAndDropTarget {
        override fun onEntered(event: DragAndDropEvent) {
            val payload = InventoryDragPayload.fromDragEvent(event) ?: return
            activeChatDropPreview = evaluateChatDrop(payload, host, isConnected, activeSubView, chatContext)
        }

        override fun onMoved(event: DragAndDropEvent) {
            val payload = InventoryDragPayload.fromDragEvent(event) ?: return
            activeChatDropPreview = evaluateChatDrop(payload, host, isConnected, activeSubView, chatContext)
        }

        override fun onExited(event: DragAndDropEvent) {
            activeChatDropPreview = null
        }

        override fun onEnded(event: DragAndDropEvent) {
            activeChatDropPreview = null
        }

        override fun onDrop(event: DragAndDropEvent): Boolean {
            activeChatDropPreview = null
            val payload = InventoryDragPayload.fromDragEvent(event) ?: return false
            executeChatDrop(payload, host, isConnected, activeSubView, chatContext, chatSnackbarHost, scope)
            return true
        }
    }
}

@Composable
private fun ImHeaderOverflowMenu(
    host: ViewerHost,
    imAiThreadKey: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    imAutoTranslate: Boolean,
    detectedSourceLang: String?,
    targetLang: String,
    onToggleAutoTranslate: () -> Unit,
    onOpenFullLog: (() -> Unit)?,
    openName: String,
    onCloseThread: () -> Unit,
    showBlockAction: Boolean,
    isConnected: Boolean,
    blocked: Boolean,
    onToggleBlock: () -> Unit,
) {
    Box {
        ThemedIconButton(
            onClick = { onExpandedChange(true) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("im_header_more_button"),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.tab_more),
            )
        }
        ThemedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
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
                leadingIcon = { Icon(imageVector = Icons.Filled.Translate, contentDescription = null) },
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
                selected = imAutoTranslate,
                onClick = {
                    onExpandedChange(false)
                    onToggleAutoTranslate()
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("im_auto_translate_chip"),
            )
            if (onOpenFullLog != null) {
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(R.string.social_presence_and_logs_chat_im_logs)) },
                    leadingIcon = { Icon(imageVector = Icons.Filled.History, contentDescription = null) },
                    onClick = {
                        onExpandedChange(false)
                        onOpenFullLog()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("im_overflow_logs_item"),
                )
            }
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.chat_im_close_thread_cd, LocaleFormatters.isolateBidi(openName))) },
                leadingIcon = { Icon(imageVector = Icons.Filled.Close, contentDescription = null) },
                onClick = {
                    onExpandedChange(false)
                    onCloseThread()
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("im_header_close_button"),
            )
            ChatAiOptOutMenuItem(host, imAiThreadKey, { onExpandedChange(false) }, "im_overflow_ai_optout_item")
            if (showBlockAction) {
                ThemedDropdownMenuItem(
                    enabled = isConnected,
                    text = {
                        Text(
                            text = if (blocked) stringResource(R.string.chat_action_unblock) else stringResource(R.string.chat_action_block),
                            color = if (blocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        onExpandedChange(false)
                        onToggleBlock()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("im_overflow_block_item"),
                )
            }
        }
    }
}

@Composable
private fun GroupMuteOptionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    hasActiveRule: Boolean,
    onUnmute: () -> Unit,
    onSilence: (GroupSilenceDuration) -> Unit,
) {
    ThemedDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("group_mute_options_menu"),
    ) {
        if (hasActiveRule) {
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_unmute)) },
                onClick = {
                    onDismiss()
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
                onDismiss()
                onSilence(GroupSilenceDuration.FIFTEEN_MINUTES)
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("group_mute_option_15m"),
        )
        ThemedDropdownMenuItem(
            text = { Text(stringResource(R.string.group_mute_option_1h)) },
            onClick = {
                onDismiss()
                onSilence(GroupSilenceDuration.ONE_HOUR)
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("group_mute_option_1h"),
        )
        ThemedDropdownMenuItem(
            text = { Text(stringResource(R.string.group_mute_option_until_relog)) },
            onClick = {
                onDismiss()
                onSilence(GroupSilenceDuration.UNTIL_RELOG)
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("group_mute_option_until_relog"),
        )
        ThemedDropdownMenuItem(
            text = { Text(stringResource(R.string.group_mute_option_indefinite)) },
            onClick = {
                onDismiss()
                onSilence(GroupSilenceDuration.INDEFINITE)
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("group_mute_option_indefinite"),
        )
    }
}

private class ChatVoiceCallController(
    val isBusy: Boolean,
    val feedback: AsyncActionFeedback,
    val requestAndStart: () -> Unit,
    val retry: () -> Unit,
    val dismiss: () -> Unit,
)

@Composable
private fun rememberChatVoiceCallController(
    host: ViewerHost,
    scopeKey: String,
    sessionId: UUID?,
    label: String,
    isGroupCall: Boolean,
    targetAgentId: UUID? = null,
): ChatVoiceCallController {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val callActionState by host.voiceActionCoordinator.callState.collectAsState()
    val busyCallingLabel = stringResource(R.string.voice_action_busy_calling)
    val callFailedMsg = stringResource(R.string.voice_call_start_failed)
    val micPermRequester = rememberMicrophonePermissionRequester(
        host = host,
        reason = MicrophonePermissionReason.VOICE,
    )
    fun launchCall() {
        val targetSessionId = sessionId ?: return
        val _ = host.voiceActionCoordinator.tryLaunch(
            scope = scope,
            group = VoiceActionGroup.CALL_SIGNALING,
            runningLabel = busyCallingLabel,
            scopeKey = scopeKey,
            formatFailure = { formatVoiceFailure(ctx, it, callFailedMsg, isCallAction = true) },
        ) {
            host.session.startVoiceCallResult(
                sessionId = targetSessionId,
                label = label,
                isGroupCall = isGroupCall,
                targetAgentId = targetAgentId,
            )
        }
    }
    return ChatVoiceCallController(
        isBusy = callActionState.isBusy,
        feedback = callActionState.feedbackForScope(scopeKey),
        requestAndStart = {
            micPermRequester.request(
                onGranted = { launchCall() },
                onDenied = {
                    host.session.voice.setMicrophoneMuted(true)
                    launchCall()
                },
            )
        },
        retry = { launchCall() },
        dismiss = { host.voiceActionCoordinator.dismiss(VoiceActionGroup.CALL_SIGNALING, scopeKey) },
    )
}

@Composable
private fun ChatVoiceCallIconButton(
    controller: ChatVoiceCallController,
    label: String,
    testTag: String,
) {
    ThemedIconButton(
        onClick = controller.requestAndStart,
        enabled = !controller.isBusy,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .testTag(testTag),
    ) {
        Icon(
            imageVector = Icons.Filled.Call,
            contentDescription = stringResource(R.string.social_voice_start_call_cd, LocaleFormatters.isolateBidi(label)),
        )
    }
}

@Composable
private fun ChatVoiceCallFeedbackBanner(
    controller: ChatVoiceCallController,
    canRetry: Boolean,
    testTag: String,
) {
    LinkpointInlineStatusBanner(
        feedback = controller.feedback,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        onDismiss = controller.dismiss,
        onRetry = if (canRetry && !controller.isBusy) controller.retry else null,
        testTag = testTag,
    )
}
