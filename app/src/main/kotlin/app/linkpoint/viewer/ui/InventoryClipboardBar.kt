package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSurface

/**
 * Shared paste-copy mutation helper used by both [InventoryClipboardBar] and
 * folder rows in [InventoryClipboardActionSection].
 */
internal fun pasteInventoryClipboardIntoFolder(
    host: ViewerHost,
    ctx: Context,
    folder: InventoryFolder,
    runMutation: (String, suspend () -> Unit) -> Unit,
    onNotice: (String) -> Unit,
    onError: (String) -> Unit,
    onBulkFailures: (List<String>) -> Unit,
) {
    val entries = InventoryClipboardPolicy.pasteCopyEntries(
        host.session.inventory.value,
        folder.id,
        host.inventoryClipboard.value,
        activeGridCacheKey = host.activeGridCacheKey.value,
        activeAgentId = host.session.selfId,
    )
    if (entries.isNotEmpty()) {
        runMutation("paste") {
            val result = InventoryClipboardPolicy.executeBatchPaste(
                items = entries,
                itemIdOf = { it.itemId },
                clipboard = { host.inventoryClipboard.value },
                inventoryState = { host.session.inventory.value },
            ) { entry ->
                host.session.copyInventoryItemAsync(entry.itemId, folder.id)
            }
            host.inventoryClipboard.value = result.prunedClipboard
            val folderName = folder.name.ifBlank {
                ctx.getString(R.string.inventory_picker_root_my_inventory)
            }
            if (result.succeeded.isNotEmpty()) {
                onNotice(
                    if (result.succeeded.size == 1) {
                        ctx.getString(
                            R.string.inventory_clipboard_pasted,
                            result.succeeded.single().name,
                            folderName,
                        )
                    } else {
                        ctx.resources.getQuantityString(
                            R.plurals.inventory_clipboard_pasted_many,
                            result.succeeded.size,
                            result.succeeded.size,
                            folderName,
                        )
                    },
                )
            }
            val failureMessages = result.failures.map { (entry, cause) ->
                val reason = cause.toUserFacingError(
                    ctx,
                    fallbackMessage = ctx.getString(R.string.inventory_clipboard_paste_failed),
                )
                "${entry.name}: $reason"
            }.distinct()
            if (failureMessages.isEmpty()) {
                onBulkFailures(emptyList())
            } else if (result.succeeded.isEmpty() && failureMessages.size == 1) {
                onBulkFailures(emptyList())
                onError(failureMessages.single())
            } else {
                onBulkFailures(failureMessages)
            }
        }
    }
}

/**
 * Shared paste-as-link mutation helper used by both [InventoryClipboardBar] and
 * folder rows in [InventoryClipboardActionSection].
 */
internal fun pasteInventoryClipboardLinkIntoFolder(
    host: ViewerHost,
    ctx: Context,
    folder: InventoryFolder,
    runMutation: (String, suspend () -> Unit) -> Unit,
    onNotice: (String) -> Unit,
    onError: (String) -> Unit,
    onBulkFailures: (List<String>) -> Unit,
) {
    val payloads = InventoryClipboardPolicy.pasteLinkPayloads(
        host.session.inventory.value,
        folder.id,
        host.inventoryClipboard.value,
        activeGridCacheKey = host.activeGridCacheKey.value,
        activeAgentId = host.session.selfId,
    )
    if (payloads.isNotEmpty()) {
        runMutation("paste as link") {
            val result = InventoryClipboardPolicy.executeBatchPaste(
                items = payloads,
                itemIdOf = { it.targetId },
                clipboard = { host.inventoryClipboard.value },
                inventoryState = { host.session.inventory.value },
            ) { payload ->
                val _ = host.session.createInventoryLinkWithMetadataAsync(
                    targetId = payload.targetId,
                    targetFolderId = folder.id,
                    invType = payload.invType,
                    name = payload.name,
                    description = payload.description,
                    assetType = payload.assetType,
                )
            }
            host.inventoryClipboard.value = result.prunedClipboard
            val notice = InventoryClipboardPolicy.formatPasteLinkNotice(
                InventoryPasteLinkBatchResult(
                    succeededPayloads = result.succeeded,
                    failedPayloads = result.failures,
                ),
                folder.name,
            )
            if (notice != null) {
                onNotice(notice.asString(ctx))
            }
            val failureMessages = result.failures.map { (payload, cause) ->
                val reason = cause.toUserFacingError(
                    ctx,
                    fallbackMessage = ctx.getString(R.string.inventory_clipboard_paste_as_link_failed),
                )
                "${payload.name}: $reason"
            }.distinct()
            if (failureMessages.isEmpty()) {
                onBulkFailures(emptyList())
            } else if (result.succeeded.isEmpty() && failureMessages.size == 1) {
                onBulkFailures(emptyList())
                onError(failureMessages.single())
            } else {
                onBulkFailures(failureMessages)
            }
        }
    }
}

/**
 * Formats the confirmation notice shown after copying one or more items to the
 * session inventory clipboard. Distinguishes copyable items (Paste available)
 * from link-only items (no-copy or inventory links where only Paste as Link is
 * allowed).
 */
internal fun formatInventoryClipboardCopiedNotice(
    ctx: Context,
    entries: List<InventoryClipboardItem>,
): String {
    if (entries.isEmpty()) return ""
    return if (entries.size == 1) {
        val entry = entries.single()
        val resId = if (entry.canPasteCopy) {
            R.string.inventory_clipboard_copied
        } else {
            R.string.inventory_clipboard_copied_link_only
        }
        ctx.getString(resId, entry.name)
    } else {
        val pluralRes = if (entries.any { it.canPasteCopy }) {
            R.plurals.inventory_clipboard_copied_many
        } else {
            R.plurals.inventory_clipboard_copied_link_only_many
        }
        ctx.resources.getQuantityString(pluralRes, entries.size, entries.size)
    }
}

/**
 * Persistent compact clipboard bar rendered inside open inventory folders whenever
 * the session clipboard is non-empty. Modeled on [OutfitFolderActionBar] with
 * `>= 48.dp` touch targets and clear accessibility labels.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InventoryClipboardBar(
    clipboard: List<InventoryClipboardItem>,
    targetFolderName: String?,
    canReceivePaste: Boolean,
    canPaste: Boolean,
    canPasteAsLink: Boolean,
    pasteEnabled: Boolean,
    clearEnabled: Boolean,
    onPaste: () -> Unit,
    onPasteAsLink: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (clipboard.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val density = look.densityTokens
    val clipboardSummary = if (clipboard.size == 1) {
        LocaleFormatters.isolateBidi(clipboard.single().name)
    } else {
        pluralStringResource(
            R.plurals.inventory_clipboard_count,
            clipboard.size,
            clipboard.size,
        )
    }
    val folderFallback = stringResource(R.string.social_info_folder_fallback)
    val resolvedFolderName = LocaleFormatters.isolateBidi(
        targetFolderName?.takeIf { it.isNotBlank() } ?: folderFallback,
    )
    val pasteLabel = stringResource(R.string.inventory_action_paste)
    val pasteLinkLabel = stringResource(R.string.inventory_action_paste_as_link)
    val clearLabel = stringResource(R.string.inventory_clipboard_clear)

    ThemedSurface(
        shape = look.cardShape,
        containerColor = cs.surfaceContainerHigh,
        contentColor = cs.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("inventory_clipboard_bar"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = density.cardPadding, vertical = density.rowVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.ContentPaste,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.inventory_clipboard_bar_item, clipboardSummary),
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("inventory_clipboard_bar_label"),
                )
            }
            if (!canReceivePaste) {
                Text(
                    text = stringResource(R.string.inventory_clipboard_readonly_folder),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("inventory_clipboard_readonly_hint"),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (canPaste) {
                    ThemedHudChip(
                        label = pasteLabel,
                        icon = Icons.Filled.ContentPaste,
                        active = true,
                        enabled = pasteEnabled,
                        accessibilityLabel = stringResource(
                            R.string.inventory_clipboard_paste_cd,
                            clipboardSummary,
                            resolvedFolderName,
                        ),
                        onClick = onPaste,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_clipboard_paste"),
                    )
                }
                if (canPasteAsLink) {
                    ThemedHudChip(
                        label = pasteLinkLabel,
                        icon = Icons.Filled.Link,
                        active = !canPaste,
                        enabled = pasteEnabled,
                        stateDescription = null,
                        accessibilityLabel = stringResource(
                            R.string.inventory_clipboard_paste_link_cd,
                            clipboardSummary,
                            resolvedFolderName,
                        ),
                        onClick = onPasteAsLink,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_clipboard_paste_link"),
                    )
                }
                ThemedHudChip(
                    label = clearLabel,
                    icon = Icons.Filled.Clear,
                    enabled = clearEnabled,
                    accessibilityLabel = stringResource(R.string.inventory_clipboard_clear_cd),
                    onClick = onClear,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_clipboard_clear"),
                )
            }
        }
    }
}
