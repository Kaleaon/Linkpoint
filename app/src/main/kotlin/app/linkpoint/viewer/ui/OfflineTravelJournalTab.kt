package app.linkpoint.viewer.ui

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.SnapshotJournalEntry
import app.linkpoint.viewer.data.SnapshotJournalStore
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun OfflineTravelJournalTab(
    host: ViewerHost,
    account: OfflineHubAccountOption,
    onConnectAndTeleport: (OfflineLandmarkItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val slurlCopiedMsg = stringResource(R.string.offline_hub_landmarks_slurl_copied)
    val slurlClipLabel = stringResource(R.string.offline_hub_journal_slurl_label)
    val shareChooserTitle = stringResource(R.string.offline_hub_journal_share_slurl)

    var searchQuery by rememberSaveable(account.canonicalScope) { mutableStateOf("") }
    var statusMessage by remember(account.canonicalScope) { mutableStateOf<String?>(null) }

    val journalRevision by host.snapshotJournalStore.revision.collectAsState()
    val entries by produceState<List<SnapshotJournalEntry>?>(
        initialValue = null,
        key1 = account.canonicalScope,
        key2 = journalRevision,
    ) {
        value = withContext(Dispatchers.IO) {
            host.snapshotJournalStore.loadEntries(account.canonicalScope)
        }
    }

    val allEntries = entries.orEmpty()
    val filteredEntries = remember(allEntries, searchQuery) {
        OfflineCompanionHubLogic.filterJournalEntries(allEntries, searchQuery)
    }
    val groupedRegions = remember(filteredEntries) {
        OfflineCompanionHubLogic.groupJournalEntriesByRegion(filteredEntries)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("offline_hub_journal_tab"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ThemedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text(stringResource(R.string.offline_hub_journal_search_label)) },
            placeholder = { Text(stringResource(R.string.offline_hub_journal_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    ThemedIconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("offline_hub_journal_search_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.offline_hub_journal_clear_search_cd),
                        )
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("offline_hub_journal_search_input"),
        )

        statusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.labelMedium,
                color = cs.primary,
                modifier = Modifier
                    .linkpointPoliteStatus(msg)
                    .testTag("offline_hub_journal_status"),
            )
        }

        when {
            entries == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
                }
            }

            groupedRegions.isEmpty() -> {
                val emptyTextRes = if (allEntries.isEmpty()) {
                    R.string.offline_hub_journal_empty
                } else {
                    R.string.offline_hub_journal_empty_search
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("offline_hub_journal_empty"),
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
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("offline_hub_journal_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    for (group in groupedRegions) {
                        val headerKey = group.regionName.orEmpty()
                        item(key = "header_$headerKey") {
                            val headerLabel = group.regionName
                                ?: stringResource(R.string.offline_hub_journal_location_hidden_group)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                                    .testTag("offline_hub_journal_group_$headerKey"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = headerLabel,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.offline_hub_journal_photo_count,
                                        group.entries.size,
                                        group.entries.size,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        items(group.entries, key = { it.id }) { entry ->
                            val landmarkItem = remember(entry) {
                                OfflineCompanionHubLogic.journalEntryToOfflineLandmarkItem(entry)
                            }
                            OfflineJournalEntryCard(
                                host = host,
                                accountScope = account.canonicalScope,
                                entry = entry,
                                landmarkItem = landmarkItem,
                                onCopySlurl = { slurl ->
                                    scope.launch {
                                        clipboard.setClipEntry(
                                            ClipData.newPlainText(slurlClipLabel, slurl).toClipEntry(),
                                        )
                                        statusMessage = slurlCopiedMsg
                                    }
                                },
                                onShareSlurl = { slurl ->
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, slurl)
                                    }
                                    val _ = runCatching {
                                        context.startActivity(Intent.createChooser(shareIntent, shareChooserTitle))
                                    }
                                },
                                onConnectAndTeleport = { item -> onConnectAndTeleport(item) },
                                onRemoveEntry = {
                                    scope.launch {
                                        val _ = withContext(Dispatchers.IO) {
                                            host.snapshotJournalStore.removeEntry(account.canonicalScope, entry.id)
                                        }
                                        statusMessage = context.getString(R.string.offline_hub_journal_entry_removed)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineJournalEntryCard(
    host: ViewerHost,
    accountScope: String,
    entry: SnapshotJournalEntry,
    landmarkItem: OfflineLandmarkItem?,
    onCopySlurl: (String) -> Unit,
    onShareSlurl: (String) -> Unit,
    onConnectAndTeleport: (OfflineLandmarkItem) -> Unit,
    onRemoveEntry: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val density = LocalLinkpointLook.current.densityTokens

    val thumbnailBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = accountScope,
        key2 = entry.id,
        key3 = entry.hasThumbnail,
    ) {
        value = if (entry.hasThumbnail) {
            withContext(Dispatchers.IO) {
                host.snapshotJournalStore.loadThumbnailBitmap(accountScope, entry.id)
            }
        } else {
            null
        }
    }
    val externalUriResolvable by produceState<Boolean?>(
        initialValue = null,
        key1 = entry.contentUri,
    ) {
        value = withContext(Dispatchers.IO) {
            SnapshotJournalStore.isContentUriResolvable(context, entry.contentUri)
        }
    }
    val imageBitmap = remember(thumbnailBitmap) {
        thumbnailBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    val formattedDate = remember(entry.capturedAtEpochMs) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
            .format(Date(entry.capturedAtEpochMs))
    }

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_hub_journal_card_${entry.id}"),
        contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: full-bleed 16:9 journal thumbnail header
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.medium)
                    .background(cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                if (imageBitmap != null) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = entry.regionName ?: entry.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PhotoCamera,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("offline_hub_journal_fallback_icon_${entry.id}"),
                    )
                }
                if (entry.is360Panorama) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(LocalLinkpointLook.current.badgeShape)
                            .background(cs.primaryContainer)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("offline_hub_journal_360_badge_${entry.id}"),
                    ) {
                        Text(
                            text = stringResource(R.string.offline_hub_journal_360_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onPrimaryContainer,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = landmarkItem?.title ?: entry.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = landmarkItem?.coordinatesLabel
                        ?: stringResource(R.string.offline_hub_journal_location_hidden),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )

                if (externalUriResolvable == false) {
                    Text(
                        text = stringResource(R.string.offline_hub_journal_file_missing),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier.testTag("offline_hub_journal_missing_${entry.id}"),
                    )
                }

                if (landmarkItem != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedButton(
                            onClick = { onCopySlurl(landmarkItem.slurl) },
                            variant = ThemedButtonVariant.OUTLINED,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("offline_hub_journal_copy_slurl_${entry.id}"),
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
                            onClick = { onShareSlurl(landmarkItem.slurl) },
                            variant = ThemedButtonVariant.OUTLINED,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("offline_hub_journal_share_slurl_${entry.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.offline_hub_journal_share_slurl),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    ThemedButton(
                        onClick = { onConnectAndTeleport(landmarkItem) },
                        variant = ThemedButtonVariant.PRIMARY,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("offline_hub_journal_connect_teleport_${entry.id}"),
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

                ThemedButton(
                    onClick = onRemoveEntry,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_hub_journal_remove_${entry.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.offline_hub_journal_remove))
                }
            }
        }
    }
}
