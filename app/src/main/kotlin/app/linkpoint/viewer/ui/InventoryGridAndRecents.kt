package app.linkpoint.viewer.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropSource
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioCombinedClickable
import app.linkpoint.viewer.ui.components.audioToggleable
import app.linkpoint.viewer.ui.components.linkpointExpandableState
import java.util.UUID

internal const val INVENTORY_QUICK_RECENTS_LIMIT = 12

@Composable
internal fun InventoryQuickRecentsHost(
    host: ViewerHost,
    inv: InventoryState,
    knownNames: Map<UUID, String>,
    tab: InventoryTab,
    isGlobalSearch: Boolean,
    minCreationDateSec: Int,
    collapsed: Boolean,
    busy: Boolean,
    onToggleCollapsed: () -> Unit,
    onItemTap: (InventoryItem) -> Unit,
) {
    val quickRecentItems = remember(inv, knownNames, tab, isGlobalSearch, minCreationDateSec) {
        if (tab == InventoryTab.ALL && !isGlobalSearch) {
            inv.recentItems(
                minCreationDateSec = minCreationDateSec,
                sortOrder = InventorySortOrder.NEWEST_FIRST,
                knownNames = knownNames,
            ).take(INVENTORY_QUICK_RECENTS_LIMIT)
        } else {
            emptyList()
        }
    }
    if (quickRecentItems.isNotEmpty()) {
        InventoryQuickRecentsStrip(
            host = host,
            inv = inv,
            recentItems = quickRecentItems,
            collapsed = collapsed,
            busy = busy,
            onToggleCollapsed = onToggleCollapsed,
            onItemTap = onItemTap,
        )
    }
}

internal fun inventoryItemLeadingIcon(effectiveType: Int): ImageVector? = when (effectiveType) {
    InventoryActionLogic.ASSET_LANDMARK -> Icons.Filled.Place

    InventoryActionLogic.ASSET_NOTECARD -> Icons.Filled.Description

    InventoryActionLogic.ASSET_TEXTURE -> Icons.Filled.Image

    InventoryActionLogic.ASSET_SOUND -> Icons.AutoMirrored.Filled.VolumeUp

    InventoryActionLogic.ASSET_ANIMATION -> Icons.Filled.Animation

    InventoryActionLogic.ASSET_CLOTHING,
    InventoryActionLogic.ASSET_BODY_PART,
    -> Icons.Filled.Checkroom

    InventoryActionLogic.ASSET_OBJECT,
    InventoryActionLogic.ASSET_MESH,
    -> Icons.Filled.Inventory2

    InventoryActionLogic.ASSET_LINK_FOLDER -> Icons.Filled.Folder

    InventoryActionLogic.ASSET_SETTINGS -> Icons.Filled.WbSunny

    else -> null
}

internal fun inventoryItemFallbackIcon(effectiveType: Int): ImageVector = when (effectiveType) {
    InventoryActionLogic.ASSET_SCRIPT -> Icons.Filled.Code
    else -> inventoryItemLeadingIcon(effectiveType) ?: Icons.Filled.Inventory2
}

@Composable
internal fun InventoryQuickRecentsStrip(
    host: ViewerHost,
    inv: InventoryState,
    recentItems: List<InventoryItem>,
    collapsed: Boolean,
    busy: Boolean,
    onToggleCollapsed: () -> Unit,
    onItemTap: (InventoryItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (recentItems.isEmpty()) return
    val toggleCd = stringResource(
        if (collapsed) {
            R.string.inventory_quick_recents_expand_cd
        } else {
            R.string.inventory_quick_recents_collapse_cd
        },
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .testTag("inventory_quick_recents_strip"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .audioClickable(
                    enabled = !busy,
                    role = Role.Button,
                    onClick = onToggleCollapsed,
                )
                .linkpointExpandableState(
                    expanded = !collapsed,
                    expandedStateLabel = stringResource(R.string.a11y_state_expanded),
                    collapsedStateLabel = stringResource(R.string.a11y_state_collapsed),
                )
                .padding(horizontal = 4.dp)
                .testTag("inventory_quick_recents_toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.social_info_recent_items),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = if (collapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                contentDescription = toggleCd,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (!collapsed) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
                    .testTag("inventory_quick_recents_row"),
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                items(recentItems, key = { "quick_recent_${it.id}" }) { item ->
                    InventoryQuickRecentTile(
                        host = host,
                        inv = inv,
                        item = item,
                        busy = busy,
                        onClick = { onItemTap(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryQuickRecentTile(
    host: ViewerHost,
    inv: InventoryState,
    item: InventoryItem,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val effectiveType = remember(inv, item) { inv.effectiveAssetType(item) }
    val fallbackIcon = remember(effectiveType) { inventoryItemFallbackIcon(effectiveType) }
    Column(
        modifier = Modifier
            .width(62.dp)
            .clip(MaterialTheme.shapes.small)
            .audioClickable(
                enabled = !busy,
                role = Role.Button,
                onClick = onClick,
            )
            .testTag("inventory_quick_recent_tile_${item.id}"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ThemedSurface(
            role = ThemedSurfaceRole.TILE,
            modifier = Modifier.size(62.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            InventoryThumbnailPreview(
                host = host,
                textureId = item.thumbnailId,
                contentDescription = "",
                fallbackIcon = fallbackIcon,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = item.name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderGridCard(
    host: ViewerHost,
    folder: InventoryFolder,
    inv: InventoryState,
    showLocation: Boolean,
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    isHighlighted: Boolean = false,
    busy: Boolean = false,
    onOpen: () -> Unit,
    onOpenActions: () -> Unit,
    onToggleSelect: () -> Unit = {},
    onEnterMultiSelect: () -> Unit = {},
) {
    val parentPath = remember(inv, folder.parentId, showLocation) {
        if (!showLocation) null else folder.parentId?.let { inv.folderBreadcrumb(it) }
    }
    val highlightTagModifier = if (isHighlighted) Modifier.testTag("inventory_highlighted_row") else Modifier
    val interactionModifier = if (isMultiSelectMode) {
        Modifier.audioToggleable(
            value = isSelected,
            enabled = !busy,
            role = Role.Checkbox,
            onValueChange = { onToggleSelect() },
        )
    } else {
        Modifier.audioCombinedClickable(
            enabled = !busy,
            role = Role.Button,
            onClick = onOpen,
            onLongClick = onEnterMultiSelect,
        )
    }
    val cardContainerColor = when {
        isMultiSelectMode && isSelected -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
        isHighlighted -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
        else -> null
    }
    ThemedCard(
        containerColor = cardContainerColor,
        contentPadding = PaddingValues(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(interactionModifier)
            .testTag("inventory_grid_folder_${folder.id}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .then(highlightTagModifier),
        ) {
            InventoryThumbnailPreview(
                host = host,
                textureId = folder.thumbnailId,
                contentDescription = folder.name,
                fallbackIcon = Icons.Filled.Folder,
                modifier = Modifier.fillMaxSize(),
            )
            if (isMultiSelectMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp),
                ) {
                    SkinCheckboxIndicator(checked = isSelected, enabled = !busy)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (parentPath != null) {
                    Text(
                        text = parentPath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!isMultiSelectMode) {
                ThemedEntityIconButton(
                    icon = Icons.Filled.MoreVert,
                    actionLabel = stringResource(R.string.social_info_folder_actions),
                    entityName = folder.name,
                    enabled = !busy,
                    onClick = onOpenActions,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ItemGridCard(
    host: ViewerHost,
    item: InventoryItem,
    inv: InventoryState,
    showLocation: Boolean,
    relativeAge: String? = null,
    wornWearable: WornWearable? = null,
    isAttached: Boolean = false,
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    isHighlighted: Boolean = false,
    busy: Boolean = false,
    enableCrossPaneDrag: Boolean = false,
    onPrimaryTap: () -> Unit,
    onOpenActions: () -> Unit,
    onToggleSelect: () -> Unit = {},
    onEnterMultiSelect: () -> Unit = {},
) {
    val isWorn = wornWearable != null || isAttached
    val effectiveType = remember(inv, item) { inv.effectiveAssetType(item) }
    val fallbackIcon = remember(effectiveType) { inventoryItemFallbackIcon(effectiveType) }
    val metadata = remember(item, inv, showLocation, relativeAge) {
        buildString {
            append(InventoryActionLogic.assetTypeLabel(inv, item))
            if (showLocation) {
                append(" · ")
                append(inv.folderBreadcrumb(item.parentId))
            }
            if (relativeAge != null) {
                append(" · ")
                append(relativeAge)
            }
        }
    }
    val interactionModifier = if (isMultiSelectMode) {
        Modifier.audioToggleable(
            value = isSelected,
            enabled = !busy,
            role = Role.Checkbox,
            onValueChange = { onToggleSelect() },
        )
    } else {
        Modifier.audioCombinedClickable(
            enabled = !busy,
            role = Role.Button,
            onClick = onPrimaryTap,
            onLongClick = if (enableCrossPaneDrag) null else onEnterMultiSelect,
        )
    }
    val dragModifier = if (enableCrossPaneDrag && !isMultiSelectMode && !busy) {
        Modifier.dragAndDropSource(
            transferData = { InventoryDragPayload.fromItem(item, inv).toTransferData() },
        )
    } else {
        Modifier
    }
    val highlightTagModifier = if (isHighlighted) Modifier.testTag("inventory_highlighted_row") else Modifier
    val cardContainerColor = when {
        isMultiSelectMode && isSelected -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
        isHighlighted -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
        else -> null
    }
    ThemedCard(
        containerColor = cardContainerColor,
        contentPadding = PaddingValues(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(interactionModifier)
            .then(dragModifier)
            .testTag("inventory_grid_item_${item.id}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .then(highlightTagModifier),
        ) {
            InventoryThumbnailPreview(
                host = host,
                textureId = item.thumbnailId,
                contentDescription = item.name,
                fallbackIcon = fallbackIcon,
                fallbackTint = if (isWorn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize(),
            )
            if (isMultiSelectMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp),
                ) {
                    SkinCheckboxIndicator(checked = isSelected, enabled = !busy)
                }
            }
            if (isWorn) {
                val badgeText = stringResource(
                    if (wornWearable != null) {
                        R.string.inventory_tab_worn
                    } else {
                        R.string.social_info_attached_badge
                    },
                )
                val badgeTag = if (isAttached && wornWearable == null) {
                    "inventory_item_attached_badge"
                } else {
                    "inventory_item_worn_badge"
                }
                ThemedSurface(
                    role = ThemedSurfaceRole.BADGE,
                    shape = LocalLinkpointLook.current.badgeShape,
                    containerColor = MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .testTag(badgeTag),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metadata,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isWorn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!isMultiSelectMode) {
                ThemedEntityIconButton(
                    icon = Icons.Filled.MoreVert,
                    actionLabel = stringResource(R.string.social_info_item_actions),
                    entityName = item.name,
                    enabled = !busy,
                    onClick = onOpenActions,
                )
            }
        }
    }
}
