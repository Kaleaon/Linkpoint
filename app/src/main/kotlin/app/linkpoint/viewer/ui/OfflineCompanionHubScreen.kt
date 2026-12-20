package app.linkpoint.viewer.ui

import android.content.ClipData
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Outbox
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwitchAccount
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CachedImPeer
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.ChatLogWindow
import app.linkpoint.viewer.data.OfflineOutboxPayload
import app.linkpoint.viewer.data.OfflineOutboxResult
import app.linkpoint.viewer.data.OfflineOutfitEntry
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

private enum class OfflineHubTab { CHAT_LOGS, LANDMARKS, OUTFITS, JOURNAL, OUTBOX }

private data class OfflineChatStatus(
    val message: String,
    val isError: Boolean,
)

/**
 * Offline Companion Hub hosted inside [LoginScreen]'s `StartupOverlay.OFFLINE_HUB`.
 *
 * Reads local per-account disk & SharedPreferences data and stages encrypted per-account outbox
 * actions (IM replies, notecard drafts, deferred outfit changes) on [Dispatchers.IO]. Never touches
 * `host.session`, never opens network connections, and never reads or displays saved passwords.
 */
@Composable
internal fun OfflineCompanionHubScreen(
    host: ViewerHost,
    currentGridKey: String,
    currentResidentName: String,
    onConnectAndTeleport: (account: OfflineHubAccountOption, item: OfflineLandmarkItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val savedAccounts by host.savedAccounts.collectAsState()
    val customGrids by host.customGrids.collectAsState()
    val accountOptions = remember(savedAccounts, currentGridKey, currentResidentName, customGrids) {
        OfflineCompanionHubLogic.buildAccountOptions(
            savedAccounts = savedAccounts,
            currentGridKey = currentGridKey,
            currentResidentName = currentResidentName,
            customGrids = customGrids,
            canonicalScopeResolver = { gridKey, residentName ->
                host.prefs.canonicalAccountScope(gridKey, residentName, customGrids)
            },
        )
    }
    var selectedScope by rememberSaveable { mutableStateOf("") }
    val selectedAccount = remember(accountOptions, selectedScope, currentGridKey, currentResidentName, customGrids) {
        accountOptions.firstOrNull { it.canonicalScope == selectedScope }
            ?: OfflineCompanionHubLogic.selectInitialAccount(
                options = accountOptions,
                currentGridKey = currentGridKey,
                currentResidentName = currentResidentName,
                canonicalScopeResolver = { gridKey, residentName ->
                    host.prefs.canonicalAccountScope(gridKey, residentName, customGrids)
                },
            )
    }
    LaunchedEffect(selectedAccount?.canonicalScope) {
        selectedAccount?.canonicalScope?.let { scope ->
            if (selectedScope != scope) {
                selectedScope = scope
            }
        }
    }

    var selectedTab by rememberSaveable { mutableStateOf(OfflineHubTab.CHAT_LOGS) }
    val outboxRevision by host.offlineOutboxStore.revision.collectAsState()
    val pendingOutboxCount by produceState(
        initialValue = 0,
        key1 = selectedAccount?.canonicalScope,
        key2 = outboxRevision,
    ) {
        val scopeKey = selectedAccount?.canonicalScope
        value = if (scopeKey.isNullOrBlank()) {
            0
        } else {
            withContext(Dispatchers.IO) {
                host.offlineOutboxStore.pendingCount(scopeKey)
            }
        }
    }

    val density = LocalLinkpointLook.current.densityTokens
    ResponsiveScreenContainer(
        modifier = modifier.fillMaxSize(),
        contentModifier = Modifier.testTag("offline_hub_screen"),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudOff,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (pendingOutboxCount > 0) {
                        pluralStringResource(
                            R.plurals.offline_hub_status_offline_queued,
                            pendingOutboxCount,
                            pendingOutboxCount,
                        )
                    } else {
                        stringResource(R.string.offline_hub_status_offline_empty)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("offline_hub_status_badge"),
                )
            }

            if (accountOptions.isEmpty() || selectedAccount == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("offline_hub_no_accounts"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.offline_hub_no_account_selected),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
                return@ResponsiveScreenContainer
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.offline_hub_accounts_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
                ThemedFlowActionRow(
                    modifier = Modifier
                        .selectableGroup()
                        .testTag("offline_hub_account_selector"),
                    horizontalSpacing = 8.dp,
                ) {
                    for (account in accountOptions) {
                        ThemedHudChip(
                            label = account.displayLabel,
                            icon = Icons.Filled.SwitchAccount,
                            selected = account.canonicalScope == selectedAccount.canonicalScope,
                            role = Role.Tab,
                            onClick = { selectedScope = account.canonicalScope },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("offline_hub_account_${account.gridKey}_${account.residentName}"),
                        )
                    }
                }
            }

            ThemedFlowActionRow(
                modifier = Modifier
                    .selectableGroup()
                    .testTag("offline_hub_tabs"),
                horizontalSpacing = 8.dp,
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.offline_hub_tab_chat_logs),
                    icon = Icons.AutoMirrored.Filled.Chat,
                    selected = selectedTab == OfflineHubTab.CHAT_LOGS,
                    role = Role.Tab,
                    onClick = { selectedTab = OfflineHubTab.CHAT_LOGS },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_hub_tab_chat_logs"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.offline_hub_tab_landmarks),
                    icon = Icons.Filled.Place,
                    selected = selectedTab == OfflineHubTab.LANDMARKS,
                    role = Role.Tab,
                    onClick = { selectedTab = OfflineHubTab.LANDMARKS },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_hub_tab_landmarks"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.offline_hub_tab_outfits),
                    icon = Icons.Filled.Checkroom,
                    selected = selectedTab == OfflineHubTab.OUTFITS,
                    role = Role.Tab,
                    onClick = { selectedTab = OfflineHubTab.OUTFITS },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_hub_tab_outfits"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.offline_hub_tab_journal),
                    icon = Icons.Filled.PhotoLibrary,
                    selected = selectedTab == OfflineHubTab.JOURNAL,
                    role = Role.Tab,
                    onClick = { selectedTab = OfflineHubTab.JOURNAL },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_hub_tab_journal"),
                )
                ThemedHudChip(
                    label = if (pendingOutboxCount > 0) {
                        stringResource(R.string.offline_hub_tab_outbox_count, pendingOutboxCount)
                    } else {
                        stringResource(R.string.offline_hub_tab_outbox)
                    },
                    icon = Icons.Filled.Outbox,
                    selected = selectedTab == OfflineHubTab.OUTBOX,
                    role = Role.Tab,
                    onClick = { selectedTab = OfflineHubTab.OUTBOX },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_hub_tab_outbox"),
                )
            }

            HorizontalDivider(color = cs.outlineVariant)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                when (selectedTab) {
                    OfflineHubTab.CHAT_LOGS -> OfflineChatLogsTab(
                        host = host,
                        account = selectedAccount,
                    )

                    OfflineHubTab.LANDMARKS -> OfflineLandmarksTab(
                        host = host,
                        account = selectedAccount,
                        onConnectAndTeleport = { item ->
                            onConnectAndTeleport(selectedAccount, item)
                        },
                    )

                    OfflineHubTab.OUTFITS -> OfflineOutfitsTab(
                        host = host,
                        account = selectedAccount,
                    )

                    OfflineHubTab.JOURNAL -> OfflineTravelJournalTab(
                        host = host,
                        account = selectedAccount,
                        onConnectAndTeleport = { item ->
                            onConnectAndTeleport(selectedAccount, item)
                        },
                    )

                    OfflineHubTab.OUTBOX -> OfflineOutboxTab(
                        host = host,
                        account = selectedAccount,
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineChatLogsTab(
    host: ViewerHost,
    account: OfflineHubAccountOption,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pageSize = remember(host) { host.defaultChatLogDisplayWindow().coerceAtLeast(100) }

    var searchQuery by rememberSaveable(account.canonicalScope) { mutableStateOf("") }
    var debouncedQuery by remember(account.canonicalScope) { mutableStateOf("") }
    var selectedChannel by rememberSaveable(account.canonicalScope) { mutableStateOf(ChatLogStore.CHANNEL_ALL) }
    var displayLimit by remember(account.canonicalScope, debouncedQuery, selectedChannel) {
        mutableIntStateOf(pageSize)
    }
    var status by remember(account.canonicalScope) { mutableStateOf<OfflineChatStatus?>(null) }
    var replyTargetPeer by remember(account.canonicalScope) { mutableStateOf<ResolvedOfflineImPeer?>(null) }
    val cachedContacts by produceState(
        initialValue = emptyList(),
        key1 = account.gridKey,
    ) {
        value = withContext(Dispatchers.IO) {
            host.prefs.loadContacts(account.gridKey)
        }
    }
    val cachedPeers by produceState<List<CachedImPeer>>(
        initialValue = emptyList(),
        key1 = account.canonicalScope,
    ) {
        value = withContext(Dispatchers.IO) {
            host.offlineOutboxStore.loadImPeers(account.canonicalScope)
        }
    }
    var hasLoadedWindow by remember(account.canonicalScope, debouncedQuery, selectedChannel) {
        mutableStateOf(false)
    }
    var initialLoading by remember(account.canonicalScope, debouncedQuery, selectedChannel) {
        mutableStateOf(true)
    }
    var loadingMore by remember(account.canonicalScope, debouncedQuery, selectedChannel) {
        mutableStateOf(false)
    }
    val listState = key(account.canonicalScope, debouncedQuery, selectedChannel) {
        rememberLazyListState()
    }
    var window by remember(account.canonicalScope) {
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

    LaunchedEffect(account.canonicalScope, searchQuery) {
        if (searchQuery.isEmpty()) {
            debouncedQuery = ""
        } else {
            delay(180L)
            debouncedQuery = searchQuery
        }
    }

    LaunchedEffect(account.canonicalScope, debouncedQuery, selectedChannel, displayLimit) {
        val isInitialLoad = !hasLoadedWindow
        if (isInitialLoad) {
            initialLoading = true
        } else {
            loadingMore = true
        }
        try {
            val loaded = withContext(Dispatchers.IO) {
                host.chatLogStore.loadWindow(
                    accountKey = account.canonicalScope,
                    query = debouncedQuery,
                    channelKey = selectedChannel,
                    limit = displayLimit,
                    legacyAccountKey = account.legacyAccountKey,
                )
            }
            window = loaded
            hasLoadedWindow = true
        } finally {
            initialLoading = false
            loadingMore = false
        }
    }

    val allChannelsLabel = stringResource(R.string.offline_hub_chat_all_channels_label)
    val selectedChannelLabel = remember(window.channels, selectedChannel, allChannelsLabel) {
        if (selectedChannel == ChatLogStore.CHANNEL_ALL) {
            allChannelsLabel
        } else {
            window.channels.firstOrNull { it.first == selectedChannel }?.second ?: selectedChannel
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                SafDocumentWriter.writeStream(
                    context = context,
                    uri = uri,
                    openErrorMessage = context.getString(R.string.offline_hub_chat_export_open_failed),
                ) { out ->
                    host.chatLogStore.exportPlainText(
                        accountKey = account.canonicalScope,
                        output = out,
                        accountLabel = account.displayLabel,
                        query = debouncedQuery,
                        channelKey = selectedChannel,
                        channelLabel = selectedChannelLabel,
                        legacyAccountKey = account.legacyAccountKey,
                    )
                }
            }
            status = result.fold(
                onSuccess = { count ->
                    OfflineChatStatus(
                        message = context.resources.getQuantityString(R.plurals.offline_hub_chat_export_saved, count, count),
                        isError = false,
                    )
                },
                onFailure = { err ->
                    OfflineChatStatus(
                        message = context.getString(
                            R.string.offline_hub_chat_export_failed,
                            err.message?.takeIf { it.isNotBlank() } ?: "—",
                        ),
                        isError = true,
                    )
                },
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("offline_hub_chat_tab"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = pluralStringResource(
                    R.plurals.offline_hub_chat_stored_summary,
                    window.totalStoredCount,
                    window.totalStoredCount,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .testTag("offline_hub_chat_count"),
            )
            ThemedIconButton(
                onClick = {
                    val safeName = account.residentName
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .ifBlank { "linkpoint" }
                    val _ = exportLauncher.safeLaunch("linkpoint_chat_$safeName.txt") {
                        status = OfflineChatStatus(
                            message = context.getString(R.string.picker_file_unavailable),
                            isError = true,
                        )
                    }
                },
                enabled = window.totalMatchingCount > 0,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("offline_hub_chat_export_save"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = stringResource(R.string.offline_hub_chat_export_save_cd),
                )
            }
            ThemedIconButton(
                onClick = {
                    scope.launch {
                        val safeName = account.residentName
                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                            .ifBlank { "linkpoint" }
                        val shareResult = withContext(Dispatchers.IO) {
                            runCatching {
                                val sharedDir = File(context.cacheDir, "shared").apply {
                                    val _ = mkdirs()
                                }
                                val shareFile = File(sharedDir, "linkpoint_chat_$safeName.txt")
                                val exportedCount = FileOutputStream(shareFile).use { out ->
                                    host.chatLogStore.exportPlainText(
                                        accountKey = account.canonicalScope,
                                        output = out,
                                        accountLabel = account.displayLabel,
                                        query = debouncedQuery,
                                        channelKey = selectedChannel,
                                        channelLabel = selectedChannelLabel,
                                        legacyAccountKey = account.legacyAccountKey,
                                    )
                                }
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.files",
                                    shareFile,
                                )
                                uri to exportedCount
                            }
                        }
                        shareResult.fold(
                            onSuccess = { (uri, _) ->
                                val chooser = buildChatLogShareIntent(
                                    context = context,
                                    uri = uri,
                                    subject = context.getString(
                                        R.string.offline_hub_chat_share_subject,
                                        account.displayLabel,
                                    ),
                                )
                                val _ = runCatching {
                                    context.startActivity(chooser)
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    status = OfflineChatStatus(
                                        message = context.getString(R.string.offline_hub_chat_share_unavailable),
                                        isError = true,
                                    )
                                }
                            },
                            onFailure = { error ->
                                if (error is CancellationException) throw error
                                status = OfflineChatStatus(
                                    message = context.getString(
                                        R.string.offline_hub_chat_share_failed,
                                        error.message?.takeIf { it.isNotBlank() } ?: "—",
                                    ),
                                    isError = true,
                                )
                            },
                        )
                    }
                },
                enabled = window.totalMatchingCount > 0,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("offline_hub_chat_export_share"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.offline_hub_chat_export_share_cd),
                )
            }
        }

        ThemedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text(stringResource(R.string.offline_hub_chat_search_label)) },
            placeholder = { Text(stringResource(R.string.offline_hub_chat_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    ThemedIconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("offline_hub_chat_search_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.offline_hub_chat_clear_search_cd),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("offline_hub_chat_search_input"),
        )

        if (window.channels.size > 1) {
            ThemedFlowActionRow(
                modifier = Modifier
                    .selectableGroup()
                    .testTag("offline_hub_chat_channels"),
                horizontalSpacing = 6.dp,
            ) {
                for ((key, label) in window.channels) {
                    val chipLabel = if (key == ChatLogStore.CHANNEL_ALL) {
                        stringResource(R.string.offline_hub_chat_all_channel, window.totalStoredCount)
                    } else {
                        label
                    }
                    ThemedHudChip(
                        label = chipLabel,
                        selected = selectedChannel == key,
                        role = Role.Tab,
                        onClick = {
                            selectedChannel = key
                            displayLimit = pageSize
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("offline_hub_chat_channel_$key"),
                    )
                }
            }
        }

        status?.let { currentStatus ->
            if (currentStatus.isError) {
                ThemedInlineStatusBanner(
                    message = currentStatus.message,
                    tone = StatusBadgeTone.ERROR,
                    icon = Icons.Filled.ErrorOutline,
                    textStyle = MaterialTheme.typography.labelMedium,
                    liveRegionMode = LiveRegionMode.Assertive,
                    trailingAction = {
                        ThemedIconButton(
                            onClick = { status = null },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("offline_hub_chat_status_dismiss"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.offline_hub_chat_dismiss_status_cd),
                                tint = cs.error,
                            )
                        }
                    },
                    modifier = Modifier.testTag("offline_hub_chat_status"),
                )
            } else {
                Text(
                    text = currentStatus.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    modifier = Modifier
                        .linkpointPoliteStatus(currentStatus.message)
                        .testTag("offline_hub_chat_status"),
                )
            }
        }

        if (initialLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
            }
        } else if (window.records.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("offline_hub_chat_empty"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (window.totalStoredCount == 0) {
                            R.string.offline_hub_chat_empty
                        } else {
                            R.string.offline_hub_chat_empty_search
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            }
        } else {
            val youLabel = stringResource(R.string.offline_hub_chat_you)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("offline_hub_chat_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                items(
                    items = window.records,
                    key = { rec -> "${rec.timestampMs}_${rec.channelKey}_${rec.senderName}_${rec.message.hashCode()}" },
                ) { rec ->
                    val locale = Locale.getDefault()
                    val tsLabel = remember(rec.timestampMs, locale) {
                        LocaleFormatters.formatLocalizedDateTime(rec.timestampMs, locale = locale)
                    }
                    ThemedCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing / 2),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (rec.outgoing) youLabel else rec.senderName.ifBlank { "—" },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (rec.outgoing) cs.primary else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = tsLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = rec.channelLabel.ifBlank { rec.channelKey },
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = rec.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurface,
                            )
                            val resolvedPeer = remember(rec, cachedPeers, cachedContacts) {
                                OfflineCompanionHubLogic.resolveImPeerForChatRecord(
                                    record = rec,
                                    cachedPeers = cachedPeers,
                                    cachedContacts = cachedContacts,
                                )
                            }
                            if (resolvedPeer != null) {
                                ThemedButton(
                                    onClick = { replyTargetPeer = resolvedPeer },
                                    variant = ThemedButtonVariant.TONAL,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("offline_hub_chat_queue_im_${rec.channelKey}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Reply,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.offline_hub_chat_queue_im_reply))
                                }
                            }
                        }
                    }
                }
                if (window.hasMore) {
                    item(key = "load_more") {
                        val remaining = (window.totalMatchingCount - window.records.size).coerceAtLeast(0)
                        ThemedButton(
                            onClick = {
                                if (!loadingMore) {
                                    loadingMore = true
                                    displayLimit += pageSize
                                }
                            },
                            enabled = !loadingMore,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("offline_hub_chat_load_more"),
                        ) {
                            if (loadingMore) {
                                LinkpointLoadingState(
                                    layout = LinkpointLoadingLayout.Inline,
                                    size = 18.dp,
                                    label = stringResource(R.string.offline_hub_chat_loading_more),
                                    contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: LinkpointLoadingLayout.Inline inside load-more button
                                    modifier = Modifier.testTag("offline_hub_chat_load_more_loading"),
                                )
                            } else {
                                Text(pluralStringResource(R.plurals.offline_hub_chat_load_more, remaining, remaining))
                            }
                        }
                    }
                }
            }
        }
    }

    replyTargetPeer?.let { peer ->
        OfflineOutboxImReplyDialog(
            recipientName = peer.displayName,
            initialBody = "",
            isEditing = false,
            onDismiss = { replyTargetPeer = null },
            onSave = { body, onError ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        host.offlineOutboxStore.enqueueImReply(
                            accountScope = account.canonicalScope,
                            peerId = peer.peerId,
                            peerDisplayName = peer.displayName,
                            messageBody = body,
                        )
                    }
                    when (result) {
                        is OfflineOutboxResult.Ok -> {
                            replyTargetPeer = null
                            status = OfflineChatStatus(
                                message = context.getString(R.string.offline_outbox_im_queued_status, peer.displayName),
                                isError = false,
                            )
                        }

                        is OfflineOutboxResult.Error -> {
                            onError(formatOfflineOutboxError(context, result.code, result.detail))
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun OfflineLandmarksTab(
    host: ViewerHost,
    account: OfflineHubAccountOption,
    onConnectAndTeleport: (OfflineLandmarkItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val slurlCopiedMsg = stringResource(R.string.offline_hub_landmarks_slurl_copied)

    var searchQuery by rememberSaveable(account.canonicalScope) { mutableStateOf("") }
    var statusMessage by remember(account.canonicalScope) { mutableStateOf<String?>(null) }

    val loadedData by produceState<Pair<List<OfflineLandmarkItem>, List<OfflineLandmarkItem>>?>(
        initialValue = null,
        key1 = account.canonicalScope,
        key2 = account.gridKey,
        key3 = account.residentName,
    ) {
        value = withContext(Dispatchers.IO) {
            val favs = host.prefs
                .loadCachedFavoriteLandmarks(account.gridKey, account.residentName)
                .mapNotNull(OfflineCompanionHubLogic::favoriteToOfflineItem)
            val recents = host.prefs
                .loadRecentTeleportLocations(account.gridKey)
                .mapNotNull(OfflineCompanionHubLogic::recentToOfflineItem)
            favs to recents
        }
    }

    val favorites = remember(loadedData, searchQuery) {
        OfflineCompanionHubLogic.filterLandmarks(loadedData?.first.orEmpty(), searchQuery)
    }
    val recents = remember(loadedData, searchQuery) {
        OfflineCompanionHubLogic.filterLandmarks(loadedData?.second.orEmpty(), searchQuery)
    }
    val totalUnfiltered = (loadedData?.first?.size ?: 0) + (loadedData?.second?.size ?: 0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("offline_hub_landmarks_tab"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ThemedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text(stringResource(R.string.offline_hub_landmarks_search_label)) },
            placeholder = { Text(stringResource(R.string.offline_hub_landmarks_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    ThemedIconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("offline_hub_landmarks_search_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.offline_hub_landmarks_clear_search_cd),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("offline_hub_landmarks_search_input"),
        )

        statusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
                modifier = Modifier
                    .linkpointPoliteStatus(msg)
                    .testTag("offline_hub_landmarks_status"),
            )
        }

        if (loadedData == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
            }
        } else if (favorites.isEmpty() && recents.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("offline_hub_landmarks_empty"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (totalUnfiltered == 0) {
                            R.string.offline_hub_landmarks_empty
                        } else {
                            R.string.offline_hub_landmarks_empty_search
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("offline_hub_landmarks_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                if (favorites.isNotEmpty()) {
                    item(key = "favorites_header") {
                        Text(
                            text = stringResource(R.string.offline_hub_landmarks_favorites_header),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .linkpointHeading()
                                .testTag("offline_hub_favorites_header"),
                        )
                    }
                    items(
                        items = favorites,
                        key = { item -> "fav_${item.title}_${item.startLocationUri}" },
                    ) { item ->
                        OfflineLandmarkCard(
                            item = item,
                            onCopySlurl = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipData.newPlainText("SLURL", item.slurl).toClipEntry(),
                                    )
                                    statusMessage = slurlCopiedMsg
                                }
                            },
                            onConnectAndTeleport = { onConnectAndTeleport(item) },
                            testTagPrefix = "offline_hub_favorite_${item.regionName}",
                        )
                    }
                }
                if (recents.isNotEmpty()) {
                    item(key = "recents_header") {
                        Text(
                            text = stringResource(R.string.offline_hub_landmarks_recents_header),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.secondary,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .linkpointHeading()
                                .testTag("offline_hub_recents_header"),
                        )
                    }
                    items(
                        items = recents,
                        key = { item -> "recent_${item.startLocationUri}" },
                    ) { item ->
                        OfflineLandmarkCard(
                            item = item,
                            onCopySlurl = {
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipData.newPlainText("SLURL", item.slurl).toClipEntry(),
                                    )
                                    statusMessage = slurlCopiedMsg
                                }
                            },
                            onConnectAndTeleport = { onConnectAndTeleport(item) },
                            testTagPrefix = "offline_hub_recent_${item.regionName}",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineLandmarkCard(
    item: OfflineLandmarkItem,
    onCopySlurl: () -> Unit,
    onConnectAndTeleport: () -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${testTagPrefix}_card"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (item.isFavorite) Icons.Filled.Star else Icons.Filled.History,
                    contentDescription = null,
                    tint = if (item.isFavorite) cs.tertiary else cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.coordinatesLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onCopySlurl,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_copy_slurl"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.offline_hub_landmarks_copy_slurl),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onConnectAndTeleport,
                    variant = ThemedButtonVariant.PRIMARY,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_connect_teleport"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Login,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.offline_hub_landmarks_connect_teleport),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineOutfitsTab(
    host: ViewerHost,
    account: OfflineHubAccountOption,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fallbackTitle = stringResource(R.string.offline_hub_outfits_fallback_title)

    var searchQuery by rememberSaveable(account.canonicalScope) { mutableStateOf("") }
    var pinnedOnly by rememberSaveable(account.canonicalScope) { mutableStateOf(false) }
    var outfitStatus by remember(account.canonicalScope) { mutableStateOf<OfflineChatStatus?>(null) }
    var selectedDressingRoomOutfit by remember(account.canonicalScope) { mutableStateOf<OfflineOutfitEntry?>(null) }
    var lookbookRefreshRevision by remember(account.canonicalScope) { mutableIntStateOf(0) }

    val outboxRevision by host.offlineOutboxStore.revision.collectAsState()
    val queuedOutfitFolderIds by produceState<Set<java.util.UUID>>(
        initialValue = emptySet(),
        key1 = account.canonicalScope,
        key2 = outboxRevision,
    ) {
        value = withContext(Dispatchers.IO) {
            host.offlineOutboxStore.loadItems(account.canonicalScope)
                .mapNotNull { item ->
                    (item.payload as? OfflineOutboxPayload.DeferredOutfitEquip)?.folderUuidOrNull()
                }
                .toSet()
        }
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val outfits by produceState<List<OfflineOutfitEntry>?>(
        initialValue = null,
        key1 = account.canonicalScope,
        key2 = activeLocaleTags,
        key3 = Pair(defaultLocale, lookbookRefreshRevision),
    ) {
        value = withContext(Dispatchers.IO) {
            host.outfitLookbookStore.loadOfflineOutfits(
                accountScope = account.canonicalScope,
                locale = defaultLocale,
            )
        }
    }

    val allOutfits = outfits.orEmpty()
    val pinnedCount = remember(allOutfits) { allOutfits.count { it.isPinned } }
    val filteredOutfits = remember(allOutfits, searchQuery, pinnedOnly, fallbackTitle) {
        OfflineCompanionHubLogic.filterOutfits(
            entries = allOutfits,
            query = searchQuery,
            pinnedOnly = pinnedOnly,
            fallbackTitle = fallbackTitle,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("offline_hub_outfits_tab"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ThemedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text(stringResource(R.string.offline_hub_outfits_search_label)) },
            placeholder = { Text(stringResource(R.string.offline_hub_outfits_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    ThemedIconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("offline_hub_outfits_search_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.offline_hub_outfits_clear_search_cd),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("offline_hub_outfits_search_input"),
        )

        ThemedFlowActionRow(
            modifier = Modifier
                .selectableGroup()
                .testTag("offline_hub_outfits_filters"),
            horizontalSpacing = 8.dp,
        ) {
            ThemedHudChip(
                label = stringResource(R.string.offline_hub_outfits_filter_all, allOutfits.size),
                selected = !pinnedOnly,
                role = Role.Tab,
                onClick = { pinnedOnly = false },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_hub_outfits_filter_all"),
            )
            ThemedHudChip(
                label = stringResource(R.string.offline_hub_outfits_filter_pinned, pinnedCount),
                selected = pinnedOnly,
                role = Role.Tab,
                onClick = { pinnedOnly = true },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_hub_outfits_filter_pinned"),
            )
        }

        outfitStatus?.let { currentStatus ->
            if (currentStatus.isError) {
                ThemedInlineStatusBanner(
                    message = currentStatus.message,
                    tone = StatusBadgeTone.ERROR,
                    icon = Icons.Filled.ErrorOutline,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("offline_hub_outfits_status"),
                )
            } else {
                Text(
                    text = currentStatus.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    modifier = Modifier
                        .linkpointPoliteStatus(currentStatus.message)
                        .testTag("offline_hub_outfits_status"),
                )
            }
        }

        when {
            outfits == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
                }
            }

            filteredOutfits.isEmpty() -> {
                val emptyTextRes = when {
                    allOutfits.isEmpty() -> R.string.offline_hub_outfits_empty
                    searchQuery.isNotBlank() -> R.string.offline_hub_outfits_empty_search
                    pinnedOnly -> R.string.offline_hub_outfits_empty_pinned
                    else -> R.string.offline_hub_outfits_empty
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("offline_hub_outfits_empty"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(emptyTextRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("offline_hub_outfits_grid"),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(filteredOutfits, key = { it.folderId }) { entry ->
                        val outfitTitle = entry.name?.takeIf { it.isNotBlank() } ?: fallbackTitle
                        OfflineOutfitCard(
                            host = host,
                            accountScope = account.canonicalScope,
                            entry = entry,
                            fallbackTitle = fallbackTitle,
                            thumbnailRevision = lookbookRefreshRevision,
                            isQueuedForNextLogin = entry.folderId in queuedOutfitFolderIds,
                            onOpenDressingRoom = { selectedDressingRoomOutfit = entry },
                            onWearOnNextLogin = {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        host.offlineOutboxStore.enqueueOutfitEquip(
                                            accountScope = account.canonicalScope,
                                            folderId = entry.folderId,
                                            outfitTitle = outfitTitle,
                                            replace = true,
                                        )
                                    }
                                    outfitStatus = when (result) {
                                        is OfflineOutboxResult.Ok -> OfflineChatStatus(
                                            message = context.getString(
                                                R.string.offline_outbox_outfit_queued_status,
                                                outfitTitle,
                                            ),
                                            isError = false,
                                        )

                                        is OfflineOutboxResult.Error -> OfflineChatStatus(
                                            message = formatOfflineOutboxError(context, result.code, result.detail),
                                            isError = true,
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    selectedDressingRoomOutfit?.let { previewEntry ->
        val previewTitle = previewEntry.name?.takeIf { it.isNotBlank() } ?: fallbackTitle
        OfflineDressingRoomSheet(
            host = host,
            account = account,
            entry = previewEntry,
            fallbackTitle = fallbackTitle,
            isQueuedForNextLogin = previewEntry.folderId in queuedOutfitFolderIds,
            onQueueForNextLogin = {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        host.offlineOutboxStore.enqueueOutfitEquip(
                            accountScope = account.canonicalScope,
                            folderId = previewEntry.folderId,
                            outfitTitle = previewTitle,
                            replace = true,
                        )
                    }
                    outfitStatus = when (result) {
                        is OfflineOutboxResult.Ok -> OfflineChatStatus(
                            message = context.getString(
                                R.string.offline_outbox_outfit_queued_status,
                                previewTitle,
                            ),
                            isError = false,
                        )

                        is OfflineOutboxResult.Error -> OfflineChatStatus(
                            message = formatOfflineOutboxError(context, result.code, result.detail),
                            isError = true,
                        )
                    }
                }
            },
            onThumbnailSaved = { lookbookRefreshRevision += 1 },
            onDismiss = { selectedDressingRoomOutfit = null },
        )
    }
}

@Composable
private fun OfflineOutfitCard(
    host: ViewerHost,
    accountScope: String,
    entry: OfflineOutfitEntry,
    fallbackTitle: String,
    thumbnailRevision: Int,
    isQueuedForNextLogin: Boolean,
    onOpenDressingRoom: () -> Unit,
    onWearOnNextLogin: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val displayTitle = entry.name?.takeIf { it.isNotBlank() } ?: fallbackTitle
    val thumbnailBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = accountScope,
        key2 = entry.folderId,
        key3 = Pair(entry.hasThumbnail, thumbnailRevision),
    ) {
        value = if (entry.hasThumbnail) {
            withContext(Dispatchers.IO) {
                host.outfitLookbookStore.loadThumbnailBitmap(accountScope, entry.folderId)
            }
        } else {
            null
        }
    }
    val imageBitmap = remember(thumbnailBitmap) {
        thumbnailBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_hub_outfit_card_${entry.folderId}"),
        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: full-bleed 4:3 outfit thumbnail header
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(MaterialTheme.shapes.medium)
                    .background(cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .audioClickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.offline_dressing_room_open_preview_cd, displayTitle),
                            onClick = onOpenDressingRoom,
                        )
                        .testTag("offline_hub_outfit_preview_${entry.folderId}"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (imageBitmap != null) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = displayTitle,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Checkroom,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("offline_hub_outfit_fallback_icon_${entry.folderId}"),
                        )
                    }
                }
                if (entry.isPinned) {
                    Surface(
                        shape = LocalLinkpointLook.current.badgeShape,
                        color = cs.primaryContainer,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .testTag("offline_hub_outfit_pinned_${entry.folderId}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PushPin,
                                contentDescription = null,
                                tint = cs.onPrimaryContainer,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.offline_hub_outfits_pinned_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onPrimaryContainer,
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                entry.itemCount?.let { count ->
                    Text(
                        text = pluralStringResource(
                            R.plurals.world_outfit_lookbook_item_count,
                            count,
                            count,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val wearActionLabel = stringResource(
                    if (isQueuedForNextLogin) {
                        R.string.offline_hub_outfits_queued_next_login
                    } else {
                        R.string.offline_hub_outfits_wear_next_login
                    },
                )
                ThemedButton(
                    onClick = onWearOnNextLogin,
                    variant = if (isQueuedForNextLogin) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { stateDescription = wearActionLabel }
                        .testTag("offline_hub_outfit_wear_next_login_${entry.folderId}"),
                ) {
                    if (isQueuedForNextLogin) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = wearActionLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
