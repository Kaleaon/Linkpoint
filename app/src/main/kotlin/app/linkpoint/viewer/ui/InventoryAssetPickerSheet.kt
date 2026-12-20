package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID

/**
 * Reusable modal bottom sheet backed by `session.inventory` for picking a Texture
 * ([InventoryActionLogic.ASSET_TEXTURE]) or PBR Material ([InventoryActionLogic.ASSET_MATERIAL])
 * directly inside Build Studio.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventoryAssetPickerSheet(
    host: ViewerHost,
    assetType: Int,
    title: String,
    onSelect: (assetId: UUID, itemName: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val inv by session.inventory.collectAsState()
    val crawlProgress by session.inventoryCrawlProgress.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var useLibrary by remember(assetType) { mutableStateOf(false) }
    val effectiveUseLibrary = useLibrary && inv.libraryRootId != null
    val activeRootId = if (effectiveUseLibrary) inv.libraryRootId else inv.rootId
    val initialFolderId = remember(assetType, effectiveUseLibrary, inv.rootId, inv.libraryRootId, inv.folders.size) {
        BuildStudioTextureLogic.defaultFolderIdForAssetType(inv, assetType, useLibrary = effectiveUseLibrary)
    }
    var currentFolderId by remember(assetType, effectiveUseLibrary, initialFolderId) { mutableStateOf(initialFolderId) }
    var searchQuery by remember(assetType) { mutableStateOf("") }
    var loadingFolder by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var handledRefreshNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(currentFolderId, refreshNonce) {
        val folderId = currentFolderId ?: return@LaunchedEffect
        val isManualRefresh = refreshNonce != handledRefreshNonce
        handledRefreshNonce = refreshNonce
        val shouldFetch = isManualRefresh || folderId !in inv.loaded
        if (!shouldFetch) return@LaunchedEffect
        loadingFolder = true
        try {
            session.fetchInventoryFolder(folderId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best-effort folder load; empty state remains actionable.
        } finally {
            loadingFolder = false
        }
    }

    val activeFolderId = currentFolderId ?: activeRootId
    val isBlankQuery = searchQuery.isBlank()
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val browseVisible = remember(inv, activeFolderId, assetType, isBlankQuery, activeLocaleTags, defaultLocale) {
        if (!isBlankQuery || activeFolderId == null) {
            InventoryVisibleEntries(isGlobalSearch = false, folders = emptyList(), items = emptyList())
        } else {
            BuildStudioTextureLogic.filterPickerEntries(
                state = inv,
                currentFolderId = activeFolderId,
                assetType = assetType,
                query = "",
                locale = defaultLocale,
            )
        }
    }
    var asyncVisible by remember(assetType) { mutableStateOf<InventoryVisibleEntries?>(null) }
    var lastAsyncQuery by remember(assetType) { mutableStateOf(searchQuery) }
    LaunchedEffect(inv, activeFolderId, assetType, searchQuery, activeLocaleTags, defaultLocale) {
        if (searchQuery.isBlank() || activeFolderId == null) {
            asyncVisible = null
            lastAsyncQuery = searchQuery
            return@LaunchedEffect
        }
        val queryChanged = searchQuery != lastAsyncQuery
        lastAsyncQuery = searchQuery
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = queryChanged,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = asyncVisible != null,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        asyncVisible = BuildStudioTextureLogic.filterPickerEntriesOffMainThread(
            state = inv,
            currentFolderId = activeFolderId,
            assetType = assetType,
            query = searchQuery,
            dispatcher = Dispatchers.Default,
            locale = defaultLocale,
        )
    }
    val visible = if (isBlankQuery) {
        browseVisible
    } else {
        asyncVisible ?: InventoryVisibleEntries(
            isGlobalSearch = true,
            folders = emptyList(),
            items = emptyList(),
        )
    }
    val breadcrumbs = remember(inv, activeFolderId) {
        if (activeFolderId == null) emptyList() else BuildStudioTextureLogic.breadcrumbPath(inv, activeFolderId)
    }
    val parentFolderId = activeFolderId?.let { inv.folders[it]?.parentId }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = title,
        modifier = modifier.testTag("inventory_asset_picker_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .linkpointHeading(),
                )
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_picker_close"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.world_build_studio_close),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }

            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(stringResource(R.string.world_build_studio_picker_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("inventory_picker_search"),
            )

            if (inv.libraryRootId != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("inventory_picker_root_switcher"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedChip(
                        selected = !effectiveUseLibrary,
                        onClick = {
                            if (effectiveUseLibrary) {
                                useLibrary = false
                                currentFolderId = BuildStudioTextureLogic.defaultFolderIdForAssetType(
                                    inv,
                                    assetType,
                                    useLibrary = false,
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.inventory_picker_root_my_inventory)) },
                        modifier = Modifier.testTag("inventory_picker_root_personal"),
                    )
                    ThemedChip(
                        selected = effectiveUseLibrary,
                        onClick = {
                            if (!effectiveUseLibrary) {
                                useLibrary = true
                                currentFolderId = BuildStudioTextureLogic.defaultFolderIdForAssetType(
                                    inv,
                                    assetType,
                                    useLibrary = true,
                                )
                            }
                        },
                        label = { Text(stringResource(R.string.inventory_tab_library)) },
                        modifier = Modifier.testTag("inventory_picker_root_library"),
                    )
                }
            }

            if (!visible.isGlobalSearch && activeFolderId != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (parentFolderId != null && activeFolderId != inv.rootId && activeFolderId != inv.libraryRootId) {
                        ThemedIconButton(
                            onClick = { currentFolderId = parentFolderId },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("inventory_picker_up"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.world_build_studio_picker_up),
                                tint = cs.primary,
                            )
                        }
                    }
                    val pathText = breadcrumbs.joinToString(" / ") { it.name.ifBlank { "Folder" } }
                        .ifBlank { stringResource(R.string.world_build_studio_picker_root) }
                    Text(
                        text = pathText,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedIconButton(
                        onClick = { refreshNonce++ },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_picker_refresh"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.world_build_studio_picker_refresh),
                            tint = cs.primary,
                        )
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))

            if (loadingFolder) {
                Text(
                    text = stringResource(R.string.world_build_studio_picker_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            if (visible.folders.isEmpty() && visible.items.isEmpty() && !loadingFolder) {
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.world_build_studio_picker_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .testTag("inventory_picker_list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visible.folders, key = { "folder_${it.id}" }) { folder ->
                        Surface(
                            color = cs.surfaceContainerLow,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { currentFolderId = folder.id }
                                .testTag("inventory_picker_folder_${folder.id}"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = cs.primary,
                                )
                                Text(
                                    text = folder.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    items(visible.items, key = { "item_${it.id}" }) { item ->
                        val resolvedAssetId = BuildStudioTextureLogic.resolvePickerAssetId(inv, item)
                        if (resolvedAssetId != null) {
                            val displayName = BuildStudioTextureLogic.resolvePickerDisplayName(inv, item)
                            Surface(
                                color = cs.surfaceContainerHigh,
                                shape = MaterialTheme.shapes.small,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .audioClickable(role = Role.Button) {
                                        onSelect(resolvedAssetId, displayName)
                                        onDismiss()
                                    }
                                    .testTag("inventory_picker_item_${item.id}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = if (assetType == InventoryActionLogic.ASSET_MATERIAL) {
                                            Icons.Filled.Layers
                                        } else {
                                            Icons.Filled.Image
                                        },
                                        contentDescription = null,
                                        tint = cs.primary,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = resolvedAssetId.toString(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
