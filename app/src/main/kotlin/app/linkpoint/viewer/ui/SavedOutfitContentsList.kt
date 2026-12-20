package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Executes a per-item Wear/Add action and formats the outcome via
 * [InventoryActionLogic.formatOutfitActionResult] for the shared [OutfitStatusMessage] banner.
 */
internal fun executeOutfitItemWearAction(
    context: Context,
    itemName: String,
    replace: Boolean,
    action: () -> OutfitActionResult,
): OutfitStatusMessage {
    val res = action()
    val fallbackSuccess = context.getString(
        if (replace) R.string.outfits_item_wearing else R.string.outfits_item_added,
        itemName,
    )
    return OutfitStatusMessage(
        text = InventoryActionLogic.formatOutfitActionResult(context, res) { ok ->
            ok.detail?.takeIf { it.isNotBlank() } ?: fallbackSuccess
        },
        isError = !res.isSuccess,
    )
}

/**
 * Executes a per-item Take Off or Detach action and formats the outcome via
 * [InventoryActionLogic.formatOutfitActionResult] for the shared [OutfitStatusMessage] banner.
 */
internal fun executeOutfitItemTakeOffOrDetachAction(
    context: Context,
    itemName: String,
    isAttachment: Boolean,
    action: () -> OutfitActionResult,
): OutfitStatusMessage {
    val res = action()
    val fallbackSuccess = context.getString(
        if (isAttachment) R.string.outfits_item_detached else R.string.outfits_item_took_off,
        itemName,
    )
    return OutfitStatusMessage(
        text = InventoryActionLogic.formatOutfitActionResult(context, res) { ok ->
            ok.detail?.takeIf { it.isNotBlank() } ?: fallbackSuccess
        },
        isError = !res.isSuccess,
    )
}

/**
 * Removes a single saved outfit link entry via [removeItem] using the link's own [InventoryItem.id]
 * (never the resolved target UUID) and formats the outcome through
 * [InventoryActionLogic.formatOutfitActionResult].
 */
internal suspend fun executeOutfitItemRemoveFromOutfitAction(
    context: Context,
    linkItem: InventoryItem,
    isConnected: Boolean,
    successMessage: String,
    failureMessage: String,
    removeItem: suspend (UUID) -> OutfitActionResult,
): OutfitStatusMessage {
    if (linkItem.assetType != InventoryActionLogic.ASSET_LINK) {
        return OutfitStatusMessage(
            text = InventoryActionLogic.formatOutfitActionResult(
                context,
                OutfitActionResult.Failed(failureMessage),
            ) { "" },
            isError = true,
        )
    }
    if (!isConnected) {
        return OutfitStatusMessage(
            text = InventoryActionLogic.formatOutfitActionResult(
                context,
                OutfitActionResult.NotConnected,
            ) { "" },
            isError = true,
        )
    }
    return try {
        val result = removeItem(linkItem.id)
        OutfitStatusMessage(
            text = InventoryActionLogic.formatOutfitActionResult(context, result) { ok ->
                ok.detail?.takeIf { it.isNotBlank() } ?: successMessage
            },
            isError = !result.isSuccess,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val reason = e.message?.takeIf { it.isNotBlank() } ?: failureMessage
        OutfitStatusMessage(
            text = InventoryActionLogic.formatOutfitActionResult(
                context,
                OutfitActionResult.Failed(reason),
            ) { "" },
            isError = true,
        )
    }
}

/**
 * Shared expanded saved-outfit contents list used by both [SavedOutfitLookbookCard] in
 * [OutfitsAppearanceScreen] and saved outfit cards in [OutfitLookbookSheet].
 *
 * Each row displays the resolved item name, wearable/asset type label, an active worn badge when
 * equipped, an inline primary toggle button (`Add` / `Wear` / `Take Off` / `Detach`), and a 48dp
 * overflow menu for `Add`, `Wear (Replace)`, `Take Off`/`Detach`, and `Remove from outfit`.
 */
@Composable
internal fun SavedOutfitContentsList(
    folderId: UUID,
    inv: InventoryState,
    wornWearables: Map<WearableType, List<WornWearable>>,
    wornAttachmentIds: Set<UUID>,
    isLoadingContents: Boolean,
    isConnected: Boolean,
    isOutfitSwapBusy: Boolean,
    onWearItem: (InventoryItem, Boolean) -> Unit,
    onTakeOffOrDetachItem: (InventoryItem) -> Unit,
    onRemoveItemFromOutfit: (InventoryItem) -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "outfit",
    onFindOriginalItem: ((InventoryItem) -> Unit)? = null,
    onEditWearableItem: ((WornWearable) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val mutationsEnabled = isConnected && !isOutfitSwapBusy
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
        val isFolderLoaded = folderId in inv.loaded
        if (isLoadingContents || !isFolderLoaded) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .testTag("${testTagPrefix}_contents_loading_$folderId"),
            ) {
                CrystalLoader(modifier = Modifier.size(14.dp), variant = CrystalLoaderVariant.Inline)
                Text(
                    text = stringResource(R.string.outfits_loading_contents),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
        } else {
            val folderContents = remember(inv, folderId) {
                inv.items[folderId]
                    .orEmpty()
                    .filter { it.assetType != InventoryActionLogic.ASSET_LINK_FOLDER }
            }
            if (folderContents.isEmpty()) {
                Text(
                    text = stringResource(R.string.outfits_empty_contents),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            } else {
                val addLabel = stringResource(R.string.world_outfit_lookbook_add)
                val wearLabel = stringResource(R.string.world_outfit_lookbook_wear)
                val wearReplaceLabel = stringResource(R.string.social_info_wear_replace)
                val takeOffLabel = stringResource(R.string.settings_outfit_bom_dialogs_take_off)
                val detachLabel = stringResource(R.string.bom_layer_detach)
                val wornBadgeLabel = stringResource(R.string.bom_wardrobe_badge_worn)
                val inTrashBadgeLabel = stringResource(R.string.outfits_item_badge_in_trash)
                val requiredBodyPartState = stringResource(R.string.bom_layer_slot_required_body_part)
                val moreActionsLabel = stringResource(R.string.world_area_search_action_more)
                val removeFromOutfitLabel = stringResource(R.string.outfits_item_remove_from_outfit)
                val findOriginalLabel = stringResource(R.string.inventory_action_find_original)
                val editLabel = stringResource(R.string.social_info_edit)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("${testTagPrefix}_contents_$folderId"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    folderContents.forEachIndexed { index, contentItem ->
                        if (index > 0) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
                        }
                        val actionState = remember(inv, contentItem, wornWearables, wornAttachmentIds) {
                            InventoryActionLogic.resolveSavedOutfitItemActions(
                                state = inv,
                                item = contentItem,
                                wornWearables = wornWearables,
                                wornAttachmentIds = wornAttachmentIds,
                            )
                        }
                        SavedOutfitContentItemRow(
                            item = contentItem,
                            actionState = actionState,
                            mutationsEnabled = mutationsEnabled,
                            addLabel = addLabel,
                            wearLabel = wearLabel,
                            wearReplaceLabel = wearReplaceLabel,
                            takeOffLabel = takeOffLabel,
                            detachLabel = detachLabel,
                            wornBadgeLabel = wornBadgeLabel,
                            inTrashBadgeLabel = inTrashBadgeLabel,
                            requiredBodyPartState = requiredBodyPartState,
                            moreActionsLabel = moreActionsLabel,
                            removeFromOutfitLabel = removeFromOutfitLabel,
                            findOriginalLabel = findOriginalLabel,
                            editLabel = editLabel,
                            testTagPrefix = testTagPrefix,
                            onWearItem = onWearItem,
                            onTakeOffOrDetachItem = onTakeOffOrDetachItem,
                            onRemoveItemFromOutfit = onRemoveItemFromOutfit,
                            onFindOriginalItem = onFindOriginalItem,
                            onEditWearableItem = onEditWearableItem,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedOutfitContentItemRow(
    item: InventoryItem,
    actionState: SavedOutfitItemActionState,
    mutationsEnabled: Boolean,
    addLabel: String,
    wearLabel: String,
    wearReplaceLabel: String,
    takeOffLabel: String,
    detachLabel: String,
    wornBadgeLabel: String,
    inTrashBadgeLabel: String,
    requiredBodyPartState: String,
    moreActionsLabel: String,
    removeFromOutfitLabel: String,
    findOriginalLabel: String,
    editLabel: String,
    testTagPrefix: String,
    onWearItem: (InventoryItem, Boolean) -> Unit,
    onTakeOffOrDetachItem: (InventoryItem) -> Unit,
    onRemoveItemFromOutfit: (InventoryItem) -> Unit,
    onFindOriginalItem: ((InventoryItem) -> Unit)? = null,
    onEditWearableItem: ((WornWearable) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember(item.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${testTagPrefix}_item_row_${item.id}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = actionState.resolvedName,
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = actionState.typeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (actionState.isWorn) {
                Surface(
                    shape = LocalLinkpointLook.current.badgeShape,
                    color = cs.primaryContainer,
                    modifier = Modifier.testTag("${testTagPrefix}_item_worn_badge_${item.id}"),
                ) {
                    Text(
                        text = wornBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onPrimaryContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            if (actionState.isTargetInTrash) {
                Surface(
                    shape = LocalLinkpointLook.current.badgeShape,
                    color = cs.errorContainer,
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {
                            contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(
                                inTrashBadgeLabel,
                                actionState.resolvedName,
                            )
                        }
                        .testTag("${testTagPrefix}_item_trash_badge_${item.id}"),
                ) {
                    Text(
                        text = inTrashBadgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onErrorContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        val hasRowActions = actionState.primaryAction != SavedOutfitItemPrimaryAction.NONE ||
            onFindOriginalItem != null ||
            actionState.hasOverflowActions
        if (hasRowActions) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (actionState.primaryAction) {
                    SavedOutfitItemPrimaryAction.ADD -> {
                        ThemedHudChip(
                            label = addLabel,
                            icon = Icons.Filled.Add,
                            active = false,
                            enabled = mutationsEnabled,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                addLabel,
                                actionState.resolvedName,
                            ),
                            onClick = { onWearItem(item, false) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("${testTagPrefix}_item_primary_${item.id}"),
                        )
                    }

                    SavedOutfitItemPrimaryAction.WEAR -> {
                        ThemedHudChip(
                            label = wearLabel,
                            icon = Icons.Filled.Checkroom,
                            active = true,
                            enabled = mutationsEnabled,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                wearLabel,
                                actionState.resolvedName,
                            ),
                            onClick = { onWearItem(item, true) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("${testTagPrefix}_item_primary_${item.id}"),
                        )
                    }

                    SavedOutfitItemPrimaryAction.TAKE_OFF -> {
                        val primaryEnabled = mutationsEnabled && actionState.canTakeOffOrDetach
                        ThemedHudChip(
                            label = takeOffLabel,
                            icon = Icons.Filled.RemoveCircleOutline,
                            active = actionState.canTakeOffOrDetach,
                            enabled = primaryEnabled,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                takeOffLabel,
                                actionState.resolvedName,
                            ),
                            stateDescription = if (actionState.isMandatoryBodyPart) requiredBodyPartState else null,
                            onClick = { onTakeOffOrDetachItem(item) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("${testTagPrefix}_item_primary_${item.id}"),
                        )
                    }

                    SavedOutfitItemPrimaryAction.DETACH -> {
                        ThemedHudChip(
                            label = detachLabel,
                            icon = Icons.Filled.RemoveCircleOutline,
                            active = true,
                            enabled = mutationsEnabled && actionState.canTakeOffOrDetach,
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                                detachLabel,
                                actionState.resolvedName,
                            ),
                            onClick = { onTakeOffOrDetachItem(item) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("${testTagPrefix}_item_primary_${item.id}"),
                        )
                    }

                    SavedOutfitItemPrimaryAction.NONE -> {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }

                if (onFindOriginalItem != null) {
                    ThemedEntityIconButton(
                        icon = Icons.Filled.MyLocation,
                        actionLabel = findOriginalLabel,
                        entityName = actionState.resolvedName,
                        iconSize = 18.dp,
                        onClick = { onFindOriginalItem(item) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("${testTagPrefix}_item_find_original_${item.id}"),
                    )
                }

                if (actionState.hasOverflowActions) {
                    Box {
                        ThemedEntityIconButton(
                            icon = Icons.Filled.MoreVert,
                            actionLabel = moreActionsLabel,
                            entityName = actionState.resolvedName,
                            enabled = mutationsEnabled,
                            tint = cs.onSurfaceVariant,
                            iconSize = 18.dp,
                            onClick = { menuExpanded = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("${testTagPrefix}_item_overflow_${item.id}"),
                        )
                        ThemedDropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            if (actionState.canAdd) {
                                ThemedDropdownMenuItem(
                                    text = { Text(addLabel) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Add,
                                            contentDescription = null,
                                        )
                                    },
                                    enabled = mutationsEnabled,
                                    onClick = {
                                        menuExpanded = false
                                        onWearItem(item, false)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_item_menu_add_${item.id}"),
                                )
                            }
                            if (actionState.canWearReplace) {
                                val replaceLabel = if (actionState.supportsLayering) wearReplaceLabel else wearLabel
                                ThemedDropdownMenuItem(
                                    text = { Text(replaceLabel) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Checkroom,
                                            contentDescription = null,
                                        )
                                    },
                                    enabled = mutationsEnabled,
                                    onClick = {
                                        menuExpanded = false
                                        onWearItem(item, true)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_item_menu_wear_${item.id}"),
                                )
                            }
                            val wornWearable = actionState.wornWearable
                            if (actionState.canEditWearable && wornWearable != null && onEditWearableItem != null) {
                                ThemedDropdownMenuItem(
                                    text = { Text(editLabel) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Edit,
                                            contentDescription = null,
                                            tint = cs.primary,
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onEditWearableItem(wornWearable)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_item_menu_edit_${item.id}"),
                                )
                            }
                            if (actionState.isWorn) {
                                val unequipLabel = if (actionState.isAttachment) detachLabel else takeOffLabel
                                ThemedDropdownMenuItem(
                                    text = { Text(unequipLabel) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.RemoveCircleOutline,
                                            contentDescription = null,
                                        )
                                    },
                                    enabled = mutationsEnabled && actionState.canTakeOffOrDetach,
                                    onClick = {
                                        menuExpanded = false
                                        onTakeOffOrDetachItem(item)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_item_menu_take_off_${item.id}"),
                                )
                            }
                            if (actionState.canRemoveFromOutfit) {
                                ThemedDropdownMenuItem(
                                    text = { Text(removeFromOutfitLabel, color = cs.error) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = null,
                                            tint = cs.error,
                                        )
                                    },
                                    enabled = mutationsEnabled,
                                    onClick = {
                                        menuExpanded = false
                                        onRemoveItemFromOutfit(item)
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_item_menu_remove_${item.id}"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
