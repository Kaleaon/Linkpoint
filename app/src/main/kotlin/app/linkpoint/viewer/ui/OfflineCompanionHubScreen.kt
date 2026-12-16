package app.linkpoint.viewer.ui

import android.content.ClipData
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.ChatLogWindow
import app.linkpoint.viewer.data.OfflineOutfitEntry
import app.linkpoint.viewer.data.SafDocumentWriter
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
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
import java.util.Locale

private enum class OfflineHubTab { CHAT_LOGS, LANDMARKS, OUTFITS }

private val offlineChatTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

/**
 * Strictly read-only Offline Companion Hub hosted inside [LoginScreen]'s `StartupOverlay.OFFLINE_HUB`.
 *
 * Reads only local per-account disk & SharedPreferences data on [Dispatchers.IO], never touches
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

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("offline_hub_screen"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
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
                text = stringResource(R.string.offline_hub_read_only_badge),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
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
            return
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.offline_hub_accounts_label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup()
                    .testTag("offline_hub_account_selector"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .testTag("offline_hub_tabs"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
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
    var displayLimit by remember(account.canonicalScope) { mutableIntStateOf(pageSize) }
    var statusMessage by remember(account.canonicalScope) { mutableStateOf<String?>(null) }
    var loading by remember(account.canonicalScope) { mutableStateOf(true) }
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

    LaunchedEffect(searchQuery) {
        if (searchQuery.isEmpty()) {
            debouncedQuery = ""
        } else {
            delay(180L)
            debouncedQuery = searchQuery
        }
    }

    LaunchedEffect(account.canonicalScope, debouncedQuery, selectedChannel, displayLimit) {
        loading = true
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
        loading = false
    }

    val selectedChannelLabel = remember(window.channels, selectedChannel) {
        if (selectedChannel == ChatLogStore.CHANNEL_ALL) {
            "All Channels"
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
                    openErrorMessage = "Unable to open destination file.",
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
            statusMessage = result.fold(
                onSuccess = { count -> context.getString(R.string.offline_hub_chat_export_saved, count) },
                onFailure = { err ->
                    context.getString(
                        R.string.offline_hub_chat_export_failed,
                        err.message?.takeIf { it.isNotBlank() } ?: "—",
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
                text = stringResource(R.string.offline_hub_chat_stored_summary, window.totalStoredCount),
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
                    exportLauncher.launch("linkpoint_chat_$safeName.txt")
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
                                    subject = "Linkpoint Chat Log — ${account.displayLabel}",
                                )
                                val _ = runCatching {
                                    context.startActivity(chooser)
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusMessage = context.getString(R.string.offline_hub_chat_share_unavailable)
                                }
                            },
                            onFailure = { error ->
                                if (error is CancellationException) throw error
                                statusMessage = context.getString(
                                    R.string.offline_hub_chat_share_failed,
                                    error.message?.takeIf { it.isNotBlank() } ?: "—",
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup()
                    .testTag("offline_hub_chat_channels"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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

        statusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
                modifier = Modifier
                    .linkpointPoliteStatus(msg)
                    .testTag("offline_hub_chat_status"),
            )
        }

        if (loading) {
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
                    val tsLabel = remember(rec.timestampMs) {
                        Instant.ofEpochMilli(rec.timestampMs)
                            .atZone(ZoneId.systemDefault())
                            .format(offlineChatTimeFormatter)
                    }
                    ThemedCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                        }
                    }
                }
                if (window.hasMore) {
                    item(key = "load_more") {
                        val remaining = (window.totalMatchingCount - window.records.size).coerceAtLeast(0)
                        ThemedButton(
                            onClick = { displayLimit += pageSize },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("offline_hub_chat_load_more"),
                        ) {
                            Text(stringResource(R.string.offline_hub_chat_load_more, remaining))
                        }
                    }
                }
            }
        }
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
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
    val fallbackTitle = stringResource(R.string.offline_hub_outfits_fallback_title)

    val outfits by produceState<List<OfflineOutfitEntry>?>(
        initialValue = null,
        key1 = account.canonicalScope,
    ) {
        value = withContext(Dispatchers.IO) {
            host.outfitLookbookStore.loadOfflineOutfits(account.canonicalScope)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("offline_hub_outfits_tab"),
    ) {
        when {
            outfits == null -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
                }
            }

            outfits!!.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("offline_hub_outfits_empty"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.offline_hub_outfits_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("offline_hub_outfits_grid"),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(outfits!!, key = { it.folderId }) { entry ->
                        OfflineOutfitCard(
                            host = host,
                            accountScope = account.canonicalScope,
                            entry = entry,
                            fallbackTitle = fallbackTitle,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineOutfitCard(
    host: ViewerHost,
    accountScope: String,
    entry: OfflineOutfitEntry,
    fallbackTitle: String,
) {
    val cs = MaterialTheme.colorScheme
    val displayTitle = entry.name?.takeIf { it.isNotBlank() } ?: fallbackTitle
    val thumbnailBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = accountScope,
        key2 = entry.folderId,
        key3 = entry.hasThumbnail,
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
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(MaterialTheme.shapes.medium)
                    .background(cs.surfaceContainerHigh),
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
                if (entry.isPinned) {
                    Surface(
                        shape = CircleShape,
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
            }
        }
    }
}
