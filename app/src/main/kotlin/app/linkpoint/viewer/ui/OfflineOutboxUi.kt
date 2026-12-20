package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Outbox
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.OfflineOutboxError
import app.linkpoint.viewer.data.OfflineOutboxItem
import app.linkpoint.viewer.data.OfflineOutboxItemStatus
import app.linkpoint.viewer.data.OfflineOutboxLoadResult
import app.linkpoint.viewer.data.OfflineOutboxPayload
import app.linkpoint.viewer.data.OfflineOutboxResult
import app.linkpoint.viewer.data.OfflineOutboxStore
import app.linkpoint.viewer.data.OfflineOutboxSyncFailureCode
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedCheckbox
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal fun formatOfflineOutboxError(
    context: Context,
    code: OfflineOutboxError,
    detail: String? = null,
): String = when (code) {
    OfflineOutboxError.ENCRYPTION_UNAVAILABLE ->
        context.getString(R.string.offline_outbox_encryption_unavailable)

    OfflineOutboxError.QUEUE_FULL ->
        context.resources.getQuantityString(
            R.plurals.offline_outbox_queue_full,
            OfflineOutboxStore.MAX_ITEMS_PER_ACCOUNT,
            OfflineOutboxStore.MAX_ITEMS_PER_ACCOUNT,
        )

    OfflineOutboxError.EMPTY_CONTENT ->
        context.getString(R.string.offline_outbox_empty_content)

    OfflineOutboxError.NOTECARD_TOO_LARGE ->
        context.getString(R.string.offline_outbox_notecard_too_large, NotecardParser.MAX_NOTECARD_BODY_BYTES)

    OfflineOutboxError.INVALID_TARGET,
    OfflineOutboxError.ITEM_NOT_FOUND,
    -> detail?.takeIf { it.isNotBlank() } ?: context.getString(R.string.offline_outbox_empty_content)
}

internal fun formatOfflineOutboxSyncFailure(
    context: Context,
    code: OfflineOutboxSyncFailureCode,
): String = when (code) {
    OfflineOutboxSyncFailureCode.INVALID_RECIPIENT ->
        context.getString(R.string.offline_outbox_sync_error_invalid_recipient)

    OfflineOutboxSyncFailureCode.INVALID_OUTFIT_FOLDER ->
        context.getString(R.string.offline_outbox_sync_error_invalid_outfit_folder)

    OfflineOutboxSyncFailureCode.NOT_CONNECTED ->
        context.getString(R.string.offline_outbox_sync_error_not_connected)

    OfflineOutboxSyncFailureCode.INVENTORY_NOT_READY ->
        context.getString(R.string.offline_outbox_sync_error_inventory_not_ready)

    OfflineOutboxSyncFailureCode.OUTFIT_BLOCKED_BY_RLVA ->
        context.getString(R.string.offline_outbox_sync_error_outfit_rlva)

    OfflineOutboxSyncFailureCode.OUTFIT_MANDATORY_BODY_PART ->
        context.getString(R.string.offline_outbox_sync_error_outfit_mandatory_body_part)

    OfflineOutboxSyncFailureCode.OUTFIT_UNSUPPORTED_ITEM ->
        context.getString(R.string.offline_outbox_sync_error_outfit_unsupported_item)

    OfflineOutboxSyncFailureCode.OUTFIT_NOT_WORN ->
        context.getString(R.string.offline_outbox_sync_error_outfit_not_worn)

    OfflineOutboxSyncFailureCode.OUTFIT_EQUIP_FAILED ->
        context.getString(R.string.offline_outbox_sync_error_outfit_failed)

    OfflineOutboxSyncFailureCode.NETWORK_TIMEOUT ->
        context.getString(R.string.offline_outbox_sync_error_timeout)

    OfflineOutboxSyncFailureCode.NETWORK_ERROR ->
        context.getString(R.string.offline_outbox_sync_error_network)

    OfflineOutboxSyncFailureCode.SYNC_FAILED ->
        context.getString(R.string.offline_outbox_sync_error_generic)
}

@Composable
internal fun OfflineOutboxTab(
    host: ViewerHost,
    account: OfflineHubAccountOption,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    val revision by host.offlineOutboxStore.revision.collectAsState()

    var showComposeNotecard by rememberSaveable(account.canonicalScope) { mutableStateOf(false) }
    var editingItem by remember(account.canonicalScope) { mutableStateOf<OfflineOutboxItem?>(null) }
    var statusError by remember(account.canonicalScope) { mutableStateOf<String?>(null) }
    var undoJob by remember(account.canonicalScope) { mutableStateOf<Job?>(null) }

    LaunchedEffect(account.canonicalScope) {
        undoJob?.cancel()
        undoJob = null
        snack.currentSnackbarData?.dismiss()
    }

    val loadResult by produceState<OfflineOutboxLoadResult?>(
        initialValue = null,
        key1 = account.canonicalScope,
        key2 = revision,
    ) {
        value = withContext(Dispatchers.IO) {
            host.offlineOutboxStore.loadItemsResult(account.canonicalScope)
        }
    }

    val items = (loadResult as? OfflineOutboxLoadResult.Ok)?.items.orEmpty()
    val encryptionUnavailable = loadResult is OfflineOutboxLoadResult.EncryptionUnavailable

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("offline_hub_outbox_tab"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = {
                        statusError = null
                        showComposeNotecard = true
                    },
                    enabled = !encryptionUnavailable,
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_outbox_compose_notecard_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.NoteAdd,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.offline_outbox_compose_notecard))
                }
            }

            if (encryptionUnavailable) {
                ThemedInlineStatusBanner(
                    message = stringResource(R.string.offline_outbox_encryption_unavailable),
                    tone = StatusBadgeTone.ERROR,
                    icon = Icons.Filled.ErrorOutline,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("offline_outbox_encryption_error"),
                )
            }

            statusError?.let { err ->
                ThemedInlineStatusBanner(
                    message = err,
                    tone = StatusBadgeTone.ERROR,
                    icon = Icons.Filled.ErrorOutline,
                    liveRegionMode = LiveRegionMode.Assertive,
                    trailingAction = {
                        ThemedIconButton(
                            onClick = { statusError = null },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.offline_hub_chat_dismiss_status_cd),
                                tint = cs.error,
                            )
                        }
                    },
                    modifier = Modifier.testTag("offline_outbox_status_error"),
                )
            }

            when {
                loadResult == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        LinkpointLoadingState(layout = LinkpointLoadingLayout.Inline)
                    }
                }

                items.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("offline_outbox_empty"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.offline_outbox_empty),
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
                            .testTag("offline_outbox_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        items(items, key = { it.id }) { item ->
                            OfflineOutboxItemCard(
                                item = item,
                                selectable = false,
                                selected = false,
                                enabled = !encryptionUnavailable,
                                onToggleSelected = null,
                                onEdit = { editingItem = item },
                                onDiscard = {
                                    val removedItem = item
                                    val undoMessage = context.getString(R.string.offline_outbox_discarded_snackbar)
                                    val undoLabel = context.getString(R.string.offline_outbox_action_undo)
                                    undoJob?.cancel()
                                    undoJob = scope.launch {
                                        val removed = withContext(Dispatchers.IO) {
                                            host.offlineOutboxStore.removeItem(account.canonicalScope, removedItem.id)
                                        }
                                        if (removed) {
                                            val _ = showUndoSnackbar(
                                                hostState = snack,
                                                message = undoMessage,
                                                undoLabel = undoLabel,
                                                onUndo = {
                                                    scope.launch {
                                                        val restored = withContext(Dispatchers.IO) {
                                                            host.offlineOutboxStore.restoreItem(
                                                                account.canonicalScope,
                                                                removedItem,
                                                            )
                                                        }
                                                        if (restored is OfflineOutboxResult.Error) {
                                                            statusError = formatOfflineOutboxError(
                                                                context,
                                                                restored.code,
                                                                restored.detail,
                                                            )
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                },
                                onRetry = null,
                            )
                        }
                    }
                }
            }
        }

        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = fallbackSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (showComposeNotecard && !encryptionUnavailable) {
        OfflineOutboxNotecardDialog(
            initialTitle = "",
            initialDescription = "",
            initialBody = "",
            isEditing = false,
            onDismiss = { showComposeNotecard = false },
            onSave = { title, desc, body, onError ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        host.offlineOutboxStore.enqueueNotecardDraft(
                            accountScope = account.canonicalScope,
                            title = title,
                            description = desc,
                            bodyText = body,
                        )
                    }
                    when (result) {
                        is OfflineOutboxResult.Ok -> {
                            showComposeNotecard = false
                        }

                        is OfflineOutboxResult.Error -> {
                            onError(formatOfflineOutboxError(context, result.code, result.detail))
                        }
                    }
                }
            },
        )
    }

    editingItem?.let { current ->
        OfflineOutboxEditItemHost(
            item = current,
            onDismiss = { editingItem = null },
            onSaveIm = { newBody, onError ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        host.offlineOutboxStore.updateImReply(account.canonicalScope, current.id, newBody)
                    }
                    when (result) {
                        is OfflineOutboxResult.Ok -> editingItem = null
                        is OfflineOutboxResult.Error -> onError(formatOfflineOutboxError(context, result.code, result.detail))
                    }
                }
            },
            onSaveNotecard = { title, desc, body, onError ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        host.offlineOutboxStore.updateNotecardDraft(account.canonicalScope, current.id, title, desc, body)
                    }
                    when (result) {
                        is OfflineOutboxResult.Ok -> editingItem = null
                        is OfflineOutboxResult.Error -> onError(formatOfflineOutboxError(context, result.code, result.detail))
                    }
                }
            },
            onSaveOutfitMode = { replace, onError ->
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        host.offlineOutboxStore.updateOutfitEquipMode(account.canonicalScope, current.id, replace)
                    }
                    when (result) {
                        is OfflineOutboxResult.Ok -> editingItem = null
                        is OfflineOutboxResult.Error -> onError(formatOfflineOutboxError(context, result.code, result.detail))
                    }
                }
            },
        )
    }
}

@Composable
internal fun OfflineOutboxItemCard(
    item: OfflineOutboxItem,
    selectable: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onToggleSelected: ((Boolean) -> Unit)?,
    onEdit: () -> Unit,
    onDiscard: () -> Unit,
    onRetry: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val locale = Locale.getDefault()
    val tsLabel = remember(item.createdAtMs, locale) {
        LocaleFormatters.formatLocalizedDateTime(item.createdAtMs, locale = locale)
    }
    val isStale = remember(item.createdAtMs) { item.isStale() }
    val (icon, title, subtitle) = when (val payload = item.payload) {
        is OfflineOutboxPayload.QueuedImReply -> Triple(
            Icons.AutoMirrored.Filled.Chat,
            stringResource(R.string.offline_outbox_item_im_title, payload.peerDisplayName),
            payload.messageBody,
        )

        is OfflineOutboxPayload.OfflineNotecardDraft -> Triple(
            Icons.Filled.Description,
            stringResource(R.string.offline_outbox_item_notecard_title, payload.title),
            payload.bodyText.ifBlank { payload.description },
        )

        is OfflineOutboxPayload.DeferredOutfitEquip -> Triple(
            Icons.Filled.Checkroom,
            payload.outfitTitle,
            stringResource(
                if (payload.replace) {
                    R.string.offline_outbox_item_outfit_replace
                } else {
                    R.string.offline_outbox_item_outfit_add
                },
            ),
        )
    }

    val density = LocalLinkpointLook.current.densityTokens
    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_outbox_item_${item.id}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                if (selectable && onToggleSelected != null) {
                    val checkboxContentDescription = if (title.isNotBlank()) {
                        stringResource(R.string.offline_outbox_select_item_cd, title)
                    } else {
                        stringResource(R.string.offline_outbox_select_item_fallback_cd)
                    }
                    ThemedCheckbox(
                        checked = selected,
                        onCheckedChange = onToggleSelected,
                        enabled = enabled,
                        modifier = Modifier
                            .semantics { contentDescription = checkboxContentDescription }
                            .testTag("offline_outbox_select_${item.id}"),
                    )
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = tsLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                OfflineOutboxStatusBadge(status = item.status)
            }

            if (isStale) {
                Surface(
                    shape = LocalLinkpointLook.current.badgeShape,
                    color = cs.tertiaryContainer,
                    modifier = Modifier.testTag("offline_outbox_stale_${item.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Schedule,
                            contentDescription = null,
                            tint = cs.onTertiaryContainer,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = stringResource(R.string.offline_outbox_stale_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onTertiaryContainer,
                        )
                    }
                }
            }

            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val context = LocalContext.current
            val localizedError = when {
                item.lastErrorCode != null -> formatOfflineOutboxSyncFailure(context, item.lastErrorCode)

                item.status == OfflineOutboxItemStatus.FAILED || !item.lastError.isNullOrBlank() ->
                    formatOfflineOutboxSyncFailure(context, OfflineOutboxSyncFailureCode.SYNC_FAILED)

                else -> null
            }
            localizedError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier.testTag("offline_outbox_error_${item.id}"),
                )
            }

            ThemedFlowActionRow(horizontalSpacing = 8.dp) {
                ThemedButton(
                    onClick = onEdit,
                    enabled = enabled && item.status != OfflineOutboxItemStatus.SYNCING,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_outbox_edit_${item.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.offline_outbox_action_edit))
                }
                if (onRetry != null && item.status == OfflineOutboxItemStatus.FAILED) {
                    ThemedButton(
                        onClick = onRetry,
                        enabled = enabled,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("offline_outbox_retry_${item.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.offline_outbox_action_retry))
                    }
                }
                ThemedButton(
                    onClick = onDiscard,
                    enabled = enabled && item.status != OfflineOutboxItemStatus.SYNCING,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_outbox_discard_${item.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.offline_outbox_action_discard))
                }
            }
        }
    }
}

@Composable
private fun OfflineOutboxStatusBadge(status: OfflineOutboxItemStatus) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg, labelRes) = when (status) {
        OfflineOutboxItemStatus.PENDING -> Triple(cs.secondaryContainer, cs.onSecondaryContainer, R.string.offline_outbox_status_pending)
        OfflineOutboxItemStatus.SYNCING -> Triple(cs.primaryContainer, cs.onPrimaryContainer, R.string.offline_outbox_status_syncing)
        OfflineOutboxItemStatus.FAILED -> Triple(cs.errorContainer, cs.onErrorContainer, R.string.offline_outbox_status_failed)
    }
    Surface(
        shape = LocalLinkpointLook.current.badgeShape,
        color = bg,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun OfflineOutboxEditItemHost(
    item: OfflineOutboxItem,
    onDismiss: () -> Unit,
    onSaveIm: (newBody: String, onError: (String) -> Unit) -> Unit,
    onSaveNotecard: (title: String, desc: String, body: String, onError: (String) -> Unit) -> Unit,
    onSaveOutfitMode: (replace: Boolean, onError: (String) -> Unit) -> Unit,
) {
    when (val payload = item.payload) {
        is OfflineOutboxPayload.QueuedImReply -> OfflineOutboxImReplyDialog(
            recipientName = payload.peerDisplayName,
            initialBody = payload.messageBody,
            isEditing = true,
            onDismiss = onDismiss,
            onSave = onSaveIm,
        )

        is OfflineOutboxPayload.OfflineNotecardDraft -> OfflineOutboxNotecardDialog(
            initialTitle = payload.title,
            initialDescription = payload.description,
            initialBody = payload.bodyText,
            isEditing = true,
            onDismiss = onDismiss,
            onSave = onSaveNotecard,
        )

        is OfflineOutboxPayload.DeferredOutfitEquip -> OfflineOutboxOutfitEditDialog(
            outfitTitle = payload.outfitTitle,
            initialReplace = payload.replace,
            onDismiss = onDismiss,
            onSave = onSaveOutfitMode,
        )
    }
}

@Composable
internal fun OfflineOutboxImReplyDialog(
    recipientName: String,
    initialBody: String,
    isEditing: Boolean,
    onDismiss: () -> Unit,
    onSave: (body: String, onError: (String) -> Unit) -> Unit,
) {
    var body by rememberSaveable(recipientName, initialBody) { mutableStateOf(initialBody) }
    var error by remember { mutableStateOf<String?>(null) }

    ThemedDialog(
        title = stringResource(
            if (isEditing) R.string.offline_outbox_im_dialog_edit_title else R.string.offline_outbox_im_dialog_title,
        ),
        onDismissRequest = onDismiss,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_outbox_im_cancel"),
            ) {
                Text(stringResource(R.string.offline_outbox_action_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    error = null
                    onSave(body) { err -> error = err }
                },
                enabled = body.isNotBlank(),
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_outbox_im_confirm"),
            ) {
                Text(
                    stringResource(
                        if (isEditing) R.string.offline_outbox_action_save else R.string.offline_outbox_action_queue,
                    ),
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.offline_outbox_im_dialog_recipient, recipientName),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ThemedTextField(
                value = body,
                onValueChange = {
                    body = it
                    error = null
                },
                label = { Text(stringResource(R.string.offline_outbox_im_dialog_body_label)) },
                placeholder = { Text(stringResource(R.string.offline_outbox_im_dialog_body_placeholder)) },
                isError = error != null,
                minLines = 3,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(error)
                    .testTag("offline_outbox_im_body_input"),
            )
            error?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("offline_outbox_im_error"),
                )
            }
        }
    }
}

@Composable
internal fun OfflineOutboxNotecardDialog(
    initialTitle: String,
    initialDescription: String,
    initialBody: String,
    isEditing: Boolean,
    onDismiss: () -> Unit,
    onSave: (title: String, description: String, body: String, onError: (String) -> Unit) -> Unit,
) {
    var title by rememberSaveable(initialTitle) { mutableStateOf(initialTitle) }
    var description by rememberSaveable(initialDescription) { mutableStateOf(initialDescription) }
    var body by rememberSaveable(initialBody) { mutableStateOf(initialBody) }
    var error by remember { mutableStateOf<String?>(null) }

    val byteCount = remember(body) { NotecardParser.utf8ByteCount(body) }
    val isOverLimit = byteCount > NotecardParser.MAX_NOTECARD_BODY_BYTES

    ThemedDialog(
        title = stringResource(
            if (isEditing) R.string.offline_outbox_notecard_dialog_edit_title else R.string.offline_outbox_notecard_dialog_title,
        ),
        onDismissRequest = onDismiss,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_outbox_notecard_cancel"),
            ) {
                Text(stringResource(R.string.offline_outbox_action_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    error = null
                    onSave(title, description, body) { err -> error = err }
                },
                enabled = title.isNotBlank() && !isOverLimit,
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_outbox_notecard_confirm"),
            ) {
                Text(
                    stringResource(
                        if (isEditing) R.string.offline_outbox_action_save else R.string.offline_outbox_action_queue,
                    ),
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ThemedTextField(
                value = title,
                onValueChange = {
                    title = it.take(OfflineOutboxStore.MAX_NOTECARD_TITLE_CHARS)
                    error = null
                },
                label = { Text(stringResource(R.string.offline_outbox_notecard_title_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("offline_outbox_notecard_title_input"),
            )
            ThemedTextField(
                value = description,
                onValueChange = {
                    description = it.take(OfflineOutboxStore.MAX_NOTECARD_DESC_CHARS)
                    error = null
                },
                label = { Text(stringResource(R.string.offline_outbox_notecard_desc_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("offline_outbox_notecard_desc_input"),
            )
            val limitError = if (isOverLimit) {
                stringResource(
                    R.string.offline_outbox_notecard_too_large,
                    NotecardParser.MAX_NOTECARD_BODY_BYTES,
                )
            } else {
                null
            }
            ThemedTextField(
                value = body,
                onValueChange = {
                    body = it
                    error = null
                },
                label = { Text(stringResource(R.string.offline_outbox_notecard_body_label)) },
                isError = isOverLimit,
                minLines = 5,
                maxLines = 10,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointFieldError(limitError)
                    .testTag("offline_outbox_notecard_body_input"),
            )
            Text(
                text = stringResource(
                    R.string.offline_outbox_notecard_bytes_counter,
                    byteCount,
                    NotecardParser.MAX_NOTECARD_BODY_BYTES,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (isOverLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("offline_outbox_notecard_bytes_counter"),
            )
            if (limitError != null) {
                Text(
                    text = limitError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("offline_outbox_notecard_limit_error"),
                )
            }
            error?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("offline_outbox_notecard_error"),
                )
            }
        }
    }
}

@Composable
internal fun OfflineOutboxOutfitEditDialog(
    outfitTitle: String,
    initialReplace: Boolean,
    onDismiss: () -> Unit,
    onSave: (replace: Boolean, onError: (String) -> Unit) -> Unit,
) {
    var replace by rememberSaveable(outfitTitle, initialReplace) { mutableStateOf(initialReplace) }
    var error by remember { mutableStateOf<String?>(null) }

    ThemedDialog(
        title = stringResource(R.string.offline_outbox_outfit_dialog_edit_title),
        onDismissRequest = onDismiss,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.offline_outbox_action_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    error = null
                    onSave(replace) { err -> error = err }
                },
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_outbox_outfit_confirm"),
            ) {
                Text(stringResource(R.string.offline_outbox_action_save))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = outfitTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            val replaceLabel = stringResource(R.string.offline_outbox_outfit_replace_label)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = replaceLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                ThemedSwitch(
                    checked = replace,
                    onCheckedChange = { replace = it },
                    modifier = Modifier
                        .semantics { contentDescription = replaceLabel }
                        .testTag("offline_outbox_outfit_replace_switch"),
                )
            }
            error?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .linkpointAssertiveAlert()
                        .testTag("offline_outbox_outfit_error"),
                )
            }
        }
    }
}

@Composable
internal fun OfflineOutboxReadyBanner(
    pendingCount: Int,
    onReview: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    ThemedCard(
        modifier = modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .testTag("offline_outbox_ready_banner"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Icon(
                imageVector = Icons.Filled.Outbox,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.offline_outbox_banner_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.offline_outbox_banner_subtitle,
                        pendingCount,
                        pendingCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            ThemedButton(
                onClick = onReview,
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("offline_outbox_banner_review_button"),
            ) {
                Text(stringResource(R.string.offline_outbox_banner_review))
            }
            ThemedIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("offline_outbox_banner_dismiss_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.offline_outbox_banner_dismiss_cd),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OfflineOutboxReviewSheet(
    host: ViewerHost,
    items: List<OfflineOutboxItem>,
    syncing: Boolean,
    syncNotice: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var deselectedIds by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf(emptySet()) }
    var editingItem by remember { mutableStateOf<OfflineOutboxItem?>(null) }
    var pendingDiscardItem by remember { mutableStateOf<OfflineOutboxItem?>(null) }

    LaunchedEffect(items) {
        val validIds = items.mapTo(HashSet()) { it.id }
        val pruned = deselectedIds.filterTo(LinkedHashSet()) { it in validIds }
        if (pruned.size != deselectedIds.size) {
            deselectedIds = pruned
        }
        if (pendingDiscardItem?.id !in validIds) {
            pendingDiscardItem = null
        }
    }

    val selectedIds = remember(items, deselectedIds) {
        items.asSequence()
            .map { it.id }
            .filterTo(LinkedHashSet()) { it !in deselectedIds }
    }
    val approvedCount = selectedIds.size

    ThemedBottomSheet(
        onDismissRequest = { if (!syncing) onDismiss() },
        title = stringResource(R.string.offline_outbox_review_sheet_title),
        subtitle = stringResource(R.string.offline_outbox_review_sheet_subtitle),
        canDismiss = !syncing,
        closeTestTag = "offline_outbox_review_close",
        modifier = Modifier.testTag("offline_outbox_review_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            syncNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                    modifier = Modifier
                        .linkpointPoliteStatus(notice)
                        .testTag("offline_outbox_review_notice"),
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag("offline_outbox_review_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    OfflineOutboxItemCard(
                        item = item,
                        selectable = true,
                        selected = item.id in selectedIds,
                        enabled = !syncing,
                        onToggleSelected = { checked ->
                            deselectedIds = if (checked) deselectedIds - item.id else deselectedIds + item.id
                        },
                        onEdit = { editingItem = item },
                        onDiscard = { pendingDiscardItem = item },
                        onRetry = { host.syncApprovedOutboxItems(setOf(item.id)) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedButton(
                    onClick = onDismiss,
                    enabled = !syncing,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_outbox_review_later_button"),
                ) {
                    Text(stringResource(R.string.offline_outbox_review_later))
                }
                ThemedButton(
                    onClick = { host.syncApprovedOutboxItems(selectedIds) },
                    enabled = !syncing && approvedCount > 0,
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("offline_outbox_review_sync_button"),
                ) {
                    if (syncing) {
                        LinkpointLoadingState(
                            layout = LinkpointLoadingLayout.Inline,
                            size = 18.dp,
                            label = stringResource(R.string.offline_outbox_review_syncing),
                            contentPadding = PaddingValues(0.dp), // guardrail-allow-zero-padding: LinkpointLoadingLayout.Inline inside action button
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (approvedCount == items.size) {
                                stringResource(R.string.offline_outbox_review_sync_all, approvedCount)
                            } else {
                                stringResource(R.string.offline_outbox_review_sync_selected, approvedCount)
                            },
                        )
                    }
                }
            }
        }
    }

    editingItem?.let { current ->
        OfflineOutboxEditItemHost(
            item = current,
            onDismiss = { editingItem = null },
            onSaveIm = { newBody, onError ->
                when (val res = host.updatePendingOutboxImReply(current.id, newBody)) {
                    is OfflineOutboxResult.Ok -> editingItem = null
                    is OfflineOutboxResult.Error -> onError(formatOfflineOutboxError(context, res.code, res.detail))
                }
            },
            onSaveNotecard = { title, desc, body, onError ->
                when (val res = host.updatePendingOutboxNotecard(current.id, title, desc, body)) {
                    is OfflineOutboxResult.Ok -> editingItem = null
                    is OfflineOutboxResult.Error -> onError(formatOfflineOutboxError(context, res.code, res.detail))
                }
            },
            onSaveOutfitMode = { replace, onError ->
                when (val res = host.updatePendingOutboxOutfitMode(current.id, replace)) {
                    is OfflineOutboxResult.Ok -> editingItem = null
                    is OfflineOutboxResult.Error -> onError(formatOfflineOutboxError(context, res.code, res.detail))
                }
            },
        )
    }

    pendingDiscardItem?.let { target ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.offline_outbox_discard_confirm_title),
            message = stringResource(R.string.offline_outbox_discard_confirm_body),
            confirmLabel = stringResource(R.string.offline_outbox_action_discard),
            dismissLabel = stringResource(R.string.offline_outbox_action_cancel),
            onConfirm = {
                pendingDiscardItem = null
                host.discardPendingOutboxItem(target.id)
            },
            onDismiss = { pendingDiscardItem = null },
            confirmTestTag = "offline_outbox_discard_confirm_button",
            dismissTestTag = "offline_outbox_discard_cancel_button",
        )
    }
}
