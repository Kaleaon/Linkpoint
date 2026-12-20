package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.OutfitLookbookStore
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointExpandableState
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Resolves the remote Second Life texture asset UUID for an outfit folder in Official Viewer
 * priority order (`lloutfitgallery.cpp:L1320-L1371`):
 * 1. Server-synced `folder.thumbnailId` (`thumbnail.asset_id`), when non-null and non-nil.
 * 2. Legacy texture link inside `inv.items[folder.id]` (an item whose resolved asset type is
 *    `ASSET_TEXTURE = 0` with a non-nil `assetId`).
 * 3. `null` when neither is present.
 */
internal fun resolveOutfitRemoteTextureId(
    folder: InventoryFolder,
    inv: InventoryState,
): UUID? {
    val synced = folder.thumbnailId?.takeUnless { it == Messages.NULL_UUID }
    if (synced != null) return synced
    val children = inv.items[folder.id].orEmpty()
    for (item in children) {
        val resolved = inv.resolveItem(item)
        if (resolved.assetType == InventoryActionLogic.ASSET_LINK) continue
        if (inv.effectiveAssetTypeForResolved(resolved) == InventoryActionLogic.ASSET_TEXTURE) {
            val assetId = resolved.assetId?.takeUnless { it == Messages.NULL_UUID }
                ?: item.assetId?.takeUnless { it == Messages.NULL_UUID }
            if (assetId != null) return assetId
        }
    }
    return null
}

/**
 * Shared 4:3 visual thumbnail container used by both [OutfitLookbookSheet] and
 * [OutfitsAppearanceScreen]. Resolves thumbnails in Official Viewer order:
 * 1. Synced `folder.thumbnailId` via [ViewerHost.textures] (cached per account in [OutfitLookbookStore]).
 * 2. Legacy texture link inside the outfit folder.
 * 3. Per-account local WebP preview in [OutfitLookbookStore].
 * 4. Styled fallback icon with optional item count.
 */
@Composable
internal fun OutfitLookbookThumbnailBox(
    host: ViewerHost,
    folder: InventoryFolder,
    isActive: Boolean,
    isPinned: Boolean,
    thumbnailRevision: Long,
    itemCount: Int?,
    onTogglePin: () -> Unit,
    pinButtonTestTag: String,
    activeBadgeTestTag: String,
    modifier: Modifier = Modifier,
    fetchRemoteTexture: suspend (UUID) -> TextureData? = { id -> host.textures.awaitTexture(id) },
) {
    val cs = MaterialTheme.colorScheme
    val inv by host.session.inventory.collectAsState()
    val accountScope = host.activeAccountKey()
    val remoteTextureId = remember(folder.id, folder.thumbnailId, inv.items) {
        resolveOutfitRemoteTextureId(folder, inv)
    }
    val thumbnailBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = accountScope,
        key2 = folder.id,
        key3 = Triple(remoteTextureId, thumbnailRevision, folder.thumbnailId),
    ) {
        value = resolveOutfitThumbnailBitmap(
            store = host.outfitLookbookStore,
            accountScope = accountScope,
            folderId = folder.id,
            remoteTextureId = remoteTextureId,
            fetchRemoteTexture = fetchRemoteTexture,
        )
    }
    val imageBitmap = remember(thumbnailBitmap) {
        thumbnailBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(MaterialTheme.shapes.medium)
            .background(cs.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = folder.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("outfit_thumb_image_${folder.id}"),
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(8.dp).testTag("outfit_thumb_fallback_${folder.id}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Checkroom,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
                if (itemCount != null) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.world_outfit_lookbook_item_count,
                            itemCount,
                            itemCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (isActive) {
            Surface(
                shape = LocalLinkpointLook.current.badgeShape,
                color = cs.primaryContainer,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .testTag(activeBadgeTestTag),
            ) {
                Text(
                    text = stringResource(R.string.outfits_active_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        ThemedEntityIconButton(
            icon = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
            actionLabel = stringResource(
                if (isPinned) {
                    R.string.world_outfit_lookbook_unpin_action
                } else {
                    R.string.world_outfit_lookbook_pin_action
                },
            ),
            entityName = folder.name,
            tint = if (isPinned) cs.primary else cs.onSurfaceVariant,
            iconSize = 18.dp,
            onClick = onTogglePin,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag(pinButtonTestTag),
        )
    }
}

internal fun extractSavedOutfitFolderId(result: SaveOutfitResult): UUID? = when (result) {
    is SaveOutfitResult.Success -> result.folderId
    is SaveOutfitResult.PartialFailure -> result.folderId
    is SaveOutfitResult.Failed, SaveOutfitResult.NotConnected -> null
}

/**
 * Dockable lookbook sheet rendered inside `world_docked_tool_host` on [WorldScreen] so residents
 * can browse visual outfit thumbnails, filter pinned favorites, save new outfits with a live
 * viewport frame, and wear/add looks while orbiting their 3D avatar above.
 */
@Composable
fun OutfitLookbookSheet(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
    onCaptureViewportBitmap: (suspend () -> Bitmap?)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val pinnedIds by host.pinnedOutfitIds.collectAsState()
    val thumbnailRevision by host.outfitThumbnailRevision.collectAsState()
    val activeOutfitOperationFolderId by host.session.activeOutfitOperationFolderId.collectAsState()
    val isSessionOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val isOutfitMutationBusy = isSessionOutfitMutationBusy || activeOutfitOperationFolderId != null
    val isOutfitSwapBusy = isOutfitMutationBusy
    val loadContentsFailedMsg = stringResource(R.string.outfits_load_contents_failed)

    var localExpanded by rememberSaveable { mutableStateOf(true) }
    val expanded = collapsedOverride?.let { !it } ?: localExpanded
    val toggleExpanded: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localExpanded = !localExpanded
        }
    }

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var pinnedOnly by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf<OutfitStatusMessage?>(null) }
    var showSaveOutfit by remember { mutableStateOf(false) }
    var candidateThumbnail by remember { mutableStateOf<Bitmap?>(null) }
    var expandedOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var loadingOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var failedOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }

    val cofId = host.session.currentOutfitFolderId()
    val myOutfitsId = host.session.myOutfitsFolderId()
    val activeBaseOutfitId = remember(inv, cofId) { host.session.activeBaseOutfitFolderId() }

    LaunchedEffect(
        cofId,
        myOutfitsId,
        cofId != null && cofId in inv.loaded,
        myOutfitsId != null && myOutfitsId in inv.loaded,
    ) {
        val fetchError = fetchOutfitScreenFolders(
            cofId = cofId,
            myOutfitsId = myOutfitsId,
            loadedFolders = inv.loaded,
            fallbackError = "",
            fetchFolders = host.session::fetchInventoryFolders,
        )
        if (!fetchError.isNullOrBlank()) {
            status = OutfitStatusMessage(fetchError, isError = true)
        }
    }

    LaunchedEffect(isConnected) {
        if (isConnected) {
            failedOutfitIds = emptySet()
        }
    }

    LaunchedEffect(isConnected, expandedOutfitIds, inv.loaded) {
        val clearedFailed = failedOutfitIds.filter { it in inv.loaded || it !in expandedOutfitIds }
        if (clearedFailed.isNotEmpty()) {
            failedOutfitIds = failedOutfitIds - clearedFailed.toSet()
        }
        if (!isConnected) return@LaunchedEffect
        val toReload = selectExpandedOutfitFoldersToReload(
            expandedOutfitIds = expandedOutfitIds,
            loadedFolders = inv.loaded,
            loadingOutfitIds = loadingOutfitIds,
            failedOutfitIds = failedOutfitIds,
        )
        if (toReload.isEmpty()) return@LaunchedEffect
        loadingOutfitIds = loadingOutfitIds + toReload
        scope.launch {
            try {
                val err = executeInventoryFolderFetch(loadContentsFailedMsg) {
                    host.session.fetchInventoryFolders(toReload)
                }
                if (err != null) {
                    failedOutfitIds = failedOutfitIds + toReload
                    status = OutfitStatusMessage(err, isError = true)
                }
            } finally {
                loadingOutfitIds = loadingOutfitIds - toReload.toSet()
            }
        }
    }

    val outfitFolders = myOutfitsId?.let { inv.children(it) }.orEmpty()
    val pinnedCount = remember(outfitFolders, pinnedIds) {
        outfitFolders.count { it.id in pinnedIds }
    }
    val visibleOutfits = remember(outfitFolders, inv, searchQuery, pinnedIds, pinnedOnly) {
        val searched = InventoryActionLogic.filterSavedOutfits(outfitFolders, inv, searchQuery)
        val sorted = OutfitLookbookStore.sortOutfitsWithPinnedFirst(searched, pinnedIds)
        if (pinnedOnly) sorted.filter { it.id in pinnedIds } else sorted
    }

    val sheetModifier = if (expanded) {
        modifier
            .fillMaxWidth()
            .then(if (embeddedInSheet) Modifier else Modifier.fillMaxHeight(0.55f))
            .testTag("outfit_lookbook_sheet")
    } else {
        modifier
            .fillMaxWidth()
            .testTag("outfit_lookbook_sheet")
    }

    ThemedToolPanel(
        title = stringResource(R.string.settings_outfits_appearance_outfits),
        accentColor = cs.primary,
        onClose = onClose,
        closeTestTag = "outfit_lookbook_close",
        closeContentDescription = stringResource(R.string.world_outfit_lookbook_close_cd),
        showBody = expanded,
        headerActions = {
            ThemedHudChip(
                label = stringResource(R.string.outfits_save_as),
                icon = Icons.Filled.PhotoCamera,
                enabled = isConnected && !isOutfitMutationBusy,
                accessibilityLabel = stringResource(R.string.outfits_save_as_cd),
                onClick = {
                    scope.launch {
                        val captured = runCatching {
                            val live = onCaptureViewportBitmap?.invoke()
                            if (live != null) {
                                withContext(Dispatchers.Default) {
                                    val scaled = OutfitLookbookStore.downscaleThumbnail(live)
                                    if (scaled !== live && !live.isRecycled) {
                                        live.recycle()
                                    }
                                    scaled
                                }
                            } else {
                                host.captureOutfitCandidateBitmap()
                            }
                        }.getOrNull()
                        candidateThumbnail = captured
                        showSaveOutfit = true
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("outfit_lookbook_save_as"),
            )
            ThemedIconButton(
                onClick = {
                    searchOpen = !searchOpen
                    if (!searchOpen) searchQuery = ""
                },
                checked = searchOpen,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("outfit_lookbook_search_toggle"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = stringResource(R.string.world_outfit_lookbook_search_cd),
                    tint = if (searchOpen) cs.primary else cs.onSurfaceVariant,
                )
            }
            ThemedToolPanelCollapseButton(
                collapsed = !expanded,
                onToggle = toggleExpanded,
                testTag = "outfit_lookbook_collapse_toggle",
            )
        },
        embeddedInSheet = embeddedInSheet,
        modifier = sheetModifier,
    ) {
        if (searchOpen) {
            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.outfits_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        ThemedIconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("outfit_lookbook_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.outfits_search_clear_cd),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("outfit_lookbook_search_field"),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedHudChip(
                label = stringResource(R.string.world_outfit_lookbook_filter_all, outfitFolders.size),
                checked = !pinnedOnly,
                onClick = { pinnedOnly = false },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("outfit_lookbook_filter_all"),
            )
            ThemedHudChip(
                label = stringResource(R.string.world_outfit_lookbook_filter_pinned, pinnedCount),
                checked = pinnedOnly,
                onClick = { pinnedOnly = true },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("outfit_lookbook_filter_pinned"),
            )
        }

        status?.let { msg ->
            Text(
                text = msg.text,
                style = MaterialTheme.typography.labelMedium,
                color = if (msg.isError) cs.error else cs.primary,
                modifier = Modifier
                    .then(
                        if (msg.isError) {
                            Modifier.linkpointAssertiveAlert()
                        } else {
                            Modifier.linkpointPoliteStatus()
                        },
                    ).testTag("outfit_lookbook_status_banner"),
            )
        }

        if (visibleOutfits.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp)
                    .testTag("outfit_lookbook_empty"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        when {
                            searchQuery.isNotBlank() && outfitFolders.isNotEmpty() -> R.string.outfits_no_matching_saved
                            pinnedOnly -> R.string.world_outfit_lookbook_empty_pinned
                            else -> R.string.world_outfit_lookbook_empty_all
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag("outfit_lookbook_grid"),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(visibleOutfits, key = { it.id }) { folder ->
                    val isActive = folder.id == activeBaseOutfitId
                    val isPinned = folder.id in pinnedIds
                    val isThisOutfitBusy = activeOutfitOperationFolderId == folder.id
                    val isFolderExpanded = folder.id in expandedOutfitIds
                    val isFolderLoading = folder.id in loadingOutfitIds
                    val itemCount = remember(inv, folder.id) {
                        if (folder.id in inv.loaded) {
                            inv.items[folder.id]
                                .orEmpty()
                                .count { it.assetType != InventoryActionLogic.ASSET_LINK_FOLDER }
                        } else {
                            null
                        }
                    }
                    ThemedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lookbook_outfit_card_${folder.id}"),
                        border = if (isActive) BorderStroke(2.dp, cs.primary) else null,
                        accentBarColor = if (isActive) cs.primary else null,
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutfitLookbookThumbnailBox(
                                host = host,
                                folder = folder,
                                isActive = isActive,
                                isPinned = isPinned,
                                thumbnailRevision = thumbnailRevision,
                                itemCount = itemCount,
                                onTogglePin = { val _ = host.togglePinnedOutfit(folder.id) },
                                pinButtonTestTag = "lookbook_outfit_pin_${folder.id}",
                                activeBadgeTestTag = "lookbook_outfit_active_${folder.id}",
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val expandedStateLabel = stringResource(R.string.a11y_state_expanded)
                                val collapsedStateLabel = stringResource(R.string.a11y_state_collapsed)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(
                                            role = Role.Button,
                                            onClickLabel = stringResource(
                                                if (isFolderExpanded) {
                                                    R.string.outfits_collapse_contents_cd
                                                } else {
                                                    R.string.outfits_expand_contents_cd
                                                },
                                            ),
                                        ) {
                                            if (folder.id in expandedOutfitIds) {
                                                expandedOutfitIds = expandedOutfitIds - folder.id
                                                failedOutfitIds = failedOutfitIds - folder.id
                                            } else {
                                                expandedOutfitIds = expandedOutfitIds + folder.id
                                                failedOutfitIds = failedOutfitIds - folder.id
                                                if (folder.id !in inv.loaded && folder.id !in loadingOutfitIds) {
                                                    loadingOutfitIds = loadingOutfitIds + folder.id
                                                    scope.launch {
                                                        try {
                                                            val err = executeInventoryFolderFetch(loadContentsFailedMsg) {
                                                                host.session.fetchInventoryFolders(listOf(folder.id))
                                                            }
                                                            if (err != null) {
                                                                failedOutfitIds = failedOutfitIds + folder.id
                                                                status = OutfitStatusMessage(err, isError = true)
                                                            }
                                                        } finally {
                                                            loadingOutfitIds = loadingOutfitIds - folder.id
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        .linkpointExpandableState(
                                            expanded = isFolderExpanded,
                                            expandedStateLabel = expandedStateLabel,
                                            collapsedStateLabel = collapsedStateLabel,
                                        )
                                        .testTag("lookbook_outfit_expand_${folder.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = folder.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isThisOutfitBusy) {
                                        CrystalLoader(
                                            modifier = Modifier
                                                .size(16.dp)
                                                .linkpointPoliteStatus("Updating ${folder.name}…")
                                                .testTag("lookbook_outfit_busy_${folder.id}"),
                                            variant = CrystalLoaderVariant.Inline,
                                            contentDescription = null,
                                        )
                                    }
                                    Icon(
                                        imageVector = if (isFolderExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                        contentDescription = null,
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                if (isFolderExpanded) {
                                    SavedOutfitContentsList(
                                        folderId = folder.id,
                                        inv = inv,
                                        wornWearables = wornWearables,
                                        wornAttachmentIds = wornAttachmentIds,
                                        isLoadingContents = isFolderLoading,
                                        isConnected = isConnected,
                                        isOutfitSwapBusy = isOutfitSwapBusy,
                                        onWearItem = { contentItem: InventoryItem, replace: Boolean ->
                                            if (!isOutfitSwapBusy && isConnected) {
                                                val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                                                status = executeOutfitItemWearAction(
                                                    context = ctx,
                                                    itemName = resolvedName,
                                                    replace = replace,
                                                ) {
                                                    host.session.wearItemResult(contentItem, replace = replace)
                                                }
                                            }
                                        },
                                        onTakeOffOrDetachItem = { contentItem: InventoryItem ->
                                            if (!isOutfitSwapBusy && isConnected) {
                                                val itemState = InventoryActionLogic.resolveSavedOutfitItemActions(
                                                    state = inv,
                                                    item = contentItem,
                                                    wornWearables = wornWearables,
                                                    wornAttachmentIds = wornAttachmentIds,
                                                )
                                                status = executeOutfitItemTakeOffOrDetachAction(
                                                    context = ctx,
                                                    itemName = itemState.resolvedName,
                                                    isAttachment = itemState.isAttachment,
                                                ) {
                                                    host.session.takeOffOrDetachItemResult(contentItem)
                                                }
                                            }
                                        },
                                        onRemoveItemFromOutfit = { contentItem: InventoryItem ->
                                            if (!isOutfitSwapBusy && isConnected) {
                                                val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                                                scope.launch {
                                                    status = executeOutfitItemRemoveFromOutfitAction(
                                                        context = ctx,
                                                        linkItem = contentItem,
                                                        isConnected = isConnected,
                                                        successMessage = ctx.getString(R.string.outfits_item_removed_from_outfit, resolvedName),
                                                        failureMessage = ctx.getString(R.string.outfits_item_remove_from_outfit_failed, resolvedName),
                                                        removeItem = { itemId ->
                                                            host.session.removeOutfitItemLinkResult(itemId, folderId = folder.id)
                                                        },
                                                    )
                                                }
                                            }
                                        },
                                        testTagPrefix = "lookbook_outfit",
                                        onFindOriginalItem = { contentItem ->
                                            val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                                            host.requestInventoryReveal(contentItem.id, fallbackName = resolvedName)
                                        },
                                        onEditWearableItem = { worn ->
                                            host.requestWearableEdit(worn.wearableType, worn.itemId)
                                        },
                                    )
                                }
                                OutfitFolderActionBar(
                                    entityName = folder.name,
                                    enabled = isConnected && !isOutfitSwapBusy,
                                    layout = OutfitFolderActionBarLayout.INLINE_CHIPS,
                                    wearTestTag = "lookbook_outfit_wear_${folder.id}",
                                    addTestTag = "lookbook_outfit_add_${folder.id}",
                                    removeTestTag = "lookbook_outfit_remove_${folder.id}",
                                    onWear = {
                                        if (!isConnected || isOutfitSwapBusy) return@OutfitFolderActionBar
                                        scope.launch {
                                            status = ctx.executeOutfitWearAction(folder.name, replace = true) {
                                                host.session.wearOutfitFolderResult(folder.id, replace = true)
                                            }
                                        }
                                    },
                                    onAdd = {
                                        if (!isConnected || isOutfitSwapBusy) return@OutfitFolderActionBar
                                        scope.launch {
                                            status = ctx.executeOutfitWearAction(folder.name, replace = false) {
                                                host.session.wearOutfitFolderResult(folder.id, replace = false)
                                            }
                                        }
                                    },
                                    onRemove = {
                                        if (!isConnected || isOutfitSwapBusy) return@OutfitFolderActionBar
                                        scope.launch {
                                            status = ctx.executeOutfitRemoveAction(
                                                folderName = folder.name,
                                                fallbackSuccess = ctx.getString(R.string.outfits_remove_folder_success_fallback, folder.name),
                                                fallbackError = ctx.getString(R.string.outfits_remove_folder_failed_fallback, folder.name),
                                            ) {
                                                host.session.removeOutfitFolderResult(folder.id)
                                            }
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

    SaveOutfitDialogHost(
        visible = showSaveOutfit,
        host = host,
        candidateThumbnail = candidateThumbnail,
        scope = scope,
        onDismiss = {
            showSaveOutfit = false
            candidateThumbnail = null
        },
        onStatus = { status = it },
    )
}
