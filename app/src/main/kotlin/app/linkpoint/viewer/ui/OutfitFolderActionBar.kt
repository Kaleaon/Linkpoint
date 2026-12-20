package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip

internal enum class OutfitFolderActionBarLayout {
    /**
     * Single non-wrapping row for half-width 2-column grid cards: one primary `Wear` control
     * paired with a 48dp overflow menu containing `Add`, `Remove`, and any extra card actions.
     */
    COMPACT_WITH_OVERFLOW,

    /**
     * Inline action bar displaying `Wear`, `Add`, and `Remove` directly, plus an optional 48dp
     * overflow menu for secondary card actions (`Refresh Thumbnail`, `Rename`, `Delete`).
     */
    INLINE_CHIPS,
}

internal data class OutfitFolderOverflowAction(
    val label: String,
    val icon: ImageVector,
    val testTag: String,
    val enabled: Boolean = true,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * Shared outfit folder action bar used across the Outfits tab ([SavedOutfitLookbookCard]),
 * the docked 3D lookbook ([OutfitLookbookSheet]), and Inventory folder outfit controls
 * ([InventoryScreen]).
 *
 * Keeps `Wear`, `Add`, and `Remove` terminology and >= 48dp touch targets consistent across
 * all three surfaces.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OutfitFolderActionBar(
    entityName: String,
    enabled: Boolean,
    onWear: () -> Unit,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    wearTestTag: String,
    addTestTag: String,
    removeTestTag: String,
    modifier: Modifier = Modifier,
    layout: OutfitFolderActionBarLayout = OutfitFolderActionBarLayout.INLINE_CHIPS,
    itemCount: Int? = null,
    wearAccessibilityLabel: String? = null,
    addAccessibilityLabel: String? = null,
    removeAccessibilityLabel: String? = null,
    overflowButtonTestTag: String? = null,
    extraOverflowActions: List<OutfitFolderOverflowAction> = emptyList(),
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val wearBaseLabel = stringResource(R.string.world_outfit_lookbook_wear)
    val addBaseLabel = stringResource(R.string.world_outfit_lookbook_add)
    val removeLabel = stringResource(R.string.world_outfit_lookbook_remove)
    val moreLabel = stringResource(R.string.outfits_action_more)

    val wearLabel = if (itemCount != null) {
        stringResource(R.string.outfits_action_wear_count, itemCount)
    } else {
        wearBaseLabel
    }
    val addLabel = if (itemCount != null) {
        stringResource(R.string.outfits_action_add_count, itemCount)
    } else {
        addBaseLabel
    }

    val resolvedWearA11y = wearAccessibilityLabel
        ?: AccessibleControlsDefaults.formatEntityActionLabel(wearLabel, entityName)
    val resolvedAddA11y = addAccessibilityLabel
        ?: AccessibleControlsDefaults.formatEntityActionLabel(addLabel, entityName)
    val resolvedRemoveA11y = removeAccessibilityLabel
        ?: AccessibleControlsDefaults.formatEntityActionLabel(removeLabel, entityName)

    var overflowExpanded by remember { mutableStateOf(false) }

    when (layout) {
        OutfitFolderActionBarLayout.COMPACT_WITH_OVERFLOW -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedHudChip(
                    label = wearLabel,
                    icon = Icons.Filled.Checkroom,
                    active = true,
                    enabled = enabled,
                    accessibilityLabel = resolvedWearA11y,
                    onClick = onWear,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(wearTestTag),
                )
                trailingContent?.invoke()
                Box {
                    ThemedEntityIconButton(
                        icon = Icons.Filled.MoreVert,
                        actionLabel = moreLabel,
                        entityName = entityName,
                        iconSize = 18.dp,
                        onClick = { overflowExpanded = true },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .then(
                                if (overflowButtonTestTag != null) {
                                    Modifier.testTag(overflowButtonTestTag)
                                } else {
                                    Modifier
                                },
                            ),
                    )
                    ThemedDropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                    ) {
                        ThemedDropdownMenuItem(
                            text = { Text(addLabel) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Layers,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = enabled,
                            onClick = {
                                overflowExpanded = false
                                onAdd()
                            },
                            modifier = Modifier.testTag(addTestTag),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(removeLabel) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.RemoveCircleOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = enabled,
                            onClick = {
                                overflowExpanded = false
                                onRemove()
                            },
                            modifier = Modifier.testTag(removeTestTag),
                        )
                        if (extraOverflowActions.isNotEmpty()) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                            extraOverflowActions.forEach { action ->
                                ThemedDropdownMenuItem(
                                    text = { Text(action.label) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = action.icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    enabled = action.enabled,
                                    colors = if (action.isDestructive) {
                                        MenuDefaults.itemColors(
                                            textColor = cs.error,
                                            leadingIconColor = cs.error,
                                        )
                                    } else {
                                        MenuDefaults.itemColors()
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        action.onClick()
                                    },
                                    modifier = Modifier.testTag(action.testTag),
                                )
                            }
                        }
                    }
                }
            }
        }

        OutfitFolderActionBarLayout.INLINE_CHIPS -> {
            FlowRow(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedHudChip(
                    label = wearLabel,
                    icon = Icons.Filled.Checkroom,
                    active = true,
                    enabled = enabled,
                    accessibilityLabel = resolvedWearA11y,
                    onClick = onWear,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(wearTestTag),
                )
                ThemedHudChip(
                    label = addLabel,
                    icon = Icons.Filled.Layers,
                    enabled = enabled,
                    accessibilityLabel = resolvedAddA11y,
                    onClick = onAdd,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(addTestTag),
                )
                ThemedHudChip(
                    label = removeLabel,
                    icon = Icons.Filled.RemoveCircleOutline,
                    enabled = enabled,
                    accessibilityLabel = resolvedRemoveA11y,
                    onClick = onRemove,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(removeTestTag),
                )
                trailingContent?.invoke()
                if (extraOverflowActions.isNotEmpty()) {
                    Box {
                        ThemedEntityIconButton(
                            icon = Icons.Filled.MoreVert,
                            actionLabel = moreLabel,
                            entityName = entityName,
                            iconSize = 18.dp,
                            onClick = { overflowExpanded = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .then(
                                    if (overflowButtonTestTag != null) {
                                        Modifier.testTag(overflowButtonTestTag)
                                    } else {
                                        Modifier
                                    },
                                ),
                        )
                        ThemedDropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false },
                        ) {
                            extraOverflowActions.forEach { action ->
                                ThemedDropdownMenuItem(
                                    text = { Text(action.label) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = action.icon,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    enabled = action.enabled,
                                    colors = if (action.isDestructive) {
                                        MenuDefaults.itemColors(
                                            textColor = cs.error,
                                            leadingIconColor = cs.error,
                                        )
                                    } else {
                                        MenuDefaults.itemColors()
                                    },
                                    onClick = {
                                        overflowExpanded = false
                                        action.onClick()
                                    },
                                    modifier = Modifier.testTag(action.testTag),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
