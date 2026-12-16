package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/** Validation result for a candidate inventory item or folder inside [InventorySharePickerSheet]. */
internal data class InventoryShareCandidateEvaluation(
    val canShare: Boolean,
    val requiresNoCopyConfirm: Boolean,
    val hasUnloadedSubtree: Boolean,
    val blockedReason: String?,
)

/**
 * Pure, JVM-testable filtering and validation logic for [InventorySharePickerSheet].
 */
internal object InventorySharePickerLogic {
    /** True when the picker is allowed to send inventory offers to [recipientId]. */
    fun canOpenForRecipient(
        isConnected: Boolean,
        selfId: UUID?,
        recipientId: UUID,
    ): Boolean = isConnected && recipientId != Messages.NULL_UUID && recipientId != selfId

    /**
     * Resolves the active personal folder to display, falling back to [InventoryState.rootId]
     * when [currentFolderId] is `null`, belongs to the grid Library, or is absent from
     * [InventoryState.folders].
     */
    fun resolveActiveFolderId(
        state: InventoryState,
        currentFolderId: UUID?,
    ): UUID? = currentFolderId
        ?.takeUnless { state.isLibraryFolder(it) || it !in state.folders }
        ?: state.rootId

    /**
     * Resolves visible folders and items for [InventorySharePickerSheet]:
     * - When [query] is blank, shows direct child folders and direct items inside [currentFolderId].
     * - When [query] is non-blank, searches across loaded personal inventory folders and items
     *   (excluding root, Library, Trash, and Current Outfit subtrees).
     */
    fun filterEntries(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
    ): InventoryVisibleEntries {
        val trimmed = query.trim()
        return if (trimmed.isEmpty()) {
            InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = state.children(currentFolderId),
                items = state.items[currentFolderId].orEmpty()
                    .sortedBy { it.name.lowercase(Locale.ROOT) },
            )
        } else {
            val needle = trimmed.lowercase(Locale.ROOT)
            val trashId = state.trashFolderId()
            val matchingFolders = state.folders.values
                .asSequence()
                .filter { folder ->
                    folder.id != state.rootId &&
                        !state.isLibraryFolder(folder.id) &&
                        folder.id != trashId &&
                        !state.isFolderInTrash(folder.id) &&
                        !state.isCurrentOutfitFolder(folder.id) &&
                        folder.name.lowercase(Locale.ROOT).contains(needle)
                }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .toList()
            val matchingItems = state.items.values
                .asSequence()
                .flatten()
                .filter { item ->
                    !state.isLibraryItem(item) &&
                        !state.isItemInTrash(item) &&
                        !state.isItemInCurrentOutfit(item) &&
                        (
                            item.name.lowercase(Locale.ROOT).contains(needle) ||
                                item.description.lowercase(Locale.ROOT).contains(needle)
                            )
                }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .toList()
            InventoryVisibleEntries(
                isGlobalSearch = true,
                folders = matchingFolders,
                items = matchingItems,
            )
        }
    }

    /** Evaluates whether [item] can be offered to another resident using [InventoryActionLogic] rules. */
    fun evaluateItem(
        state: InventoryState,
        item: InventoryItem,
    ): InventoryShareCandidateEvaluation {
        val target = InventoryTarget.Item(item)
        val caps = InventoryActionLogic.capabilitiesFor(state, target)
        val validationError = InventoryActionLogic.shareValidationError(state, target)
        val canGive = InventoryActionLogic.canGiveItem(item)
        val blockedReason = validationError
            ?: if (!canGive) {
                if (item.isLink) {
                    "Inventory links cannot be shared directly."
                } else {
                    "This item is not transferable."
                }
            } else if (!caps.canShare) {
                "This item cannot be shared."
            } else {
                null
            }
        val canShare = blockedReason == null && caps.canShare && canGive
        return InventoryShareCandidateEvaluation(
            canShare = canShare,
            requiresNoCopyConfirm = canShare && caps.requiresNoCopyTransferConfirm,
            hasUnloadedSubtree = false,
            blockedReason = blockedReason,
        )
    }

    /** Evaluates whether [folder] can be offered to another resident using [InventoryActionLogic] rules. */
    fun evaluateFolder(
        state: InventoryState,
        folder: InventoryFolder,
    ): InventoryShareCandidateEvaluation {
        val target = InventoryTarget.Folder(folder)
        val caps = InventoryActionLogic.capabilitiesFor(state, target)
        val validationError = InventoryActionLogic.shareValidationError(state, target)
        val blockedReason = validationError
            ?: if (!caps.canShare) {
                "This folder cannot be shared."
            } else {
                null
            }
        val canShare = blockedReason == null && caps.canShare
        return InventoryShareCandidateEvaluation(
            canShare = canShare,
            requiresNoCopyConfirm = canShare && caps.requiresNoCopyTransferConfirm,
            hasUnloadedSubtree = canShare && caps.hasUnloadedShareSubtree,
            blockedReason = blockedReason,
        )
    }
}

/**
 * Shared modal bottom sheet backed by `session.inventory` for offering an inventory item or folder
 * directly to a target resident from 1-to-1 IM, resident profiles, or friend detail sheets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventorySharePickerSheet(
    host: ViewerHost,
    target: ViewerHost.InventoryShareTarget,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val inv by session.inventory.collectAsState()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.inventory_share_picker_title, target.recipientName)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = title,
        modifier = modifier.testTag("inventory_share_picker_sheet"),
    ) {
        InventorySharePickerSheetContent(
            inv = inv,
            isConnected = isConnected,
            selfId = session.selfId,
            recipientId = target.recipientId,
            recipientName = target.recipientName,
            onFetchFolder = { folderId -> session.fetchInventoryFolder(folderId) },
            onFetchSubtree = { folderId -> session.fetchInventorySubtreeAsync(folderId) },
            onShareItem = { itemId, recipientId, recipientName ->
                val _ = session.shareInventoryItem(itemId, recipientId, recipientName)
            },
            onShareFolder = { folderId, recipientId, recipientName ->
                val _ = session.shareInventoryFolderAsync(folderId, recipientId, recipientName)
            },
            onReportFeedback = { message, isError ->
                host.reportInventoryShareFeedback(
                    recipientId = target.recipientId,
                    message = message,
                    isError = isError,
                )
            },
            onDismiss = onDismiss,
            searchFieldModifier = Modifier.worldTextInputFocus(host.worldInput),
        )
    }
}

@Composable
internal fun InventorySharePickerSheetContent(
    inv: InventoryState,
    isConnected: Boolean,
    selfId: UUID?,
    recipientId: UUID,
    recipientName: String,
    onFetchFolder: suspend (UUID) -> Unit,
    onFetchSubtree: suspend (UUID) -> Unit,
    onShareItem: (itemId: UUID, recipientId: UUID, recipientName: String) -> Unit,
    onShareFolder: suspend (folderId: UUID, recipientId: UUID, recipientName: String) -> Unit,
    onReportFeedback: (message: String, isError: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    searchFieldModifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val performUiAudio = rememberUiAudioPerformer()
    val title = stringResource(R.string.inventory_share_picker_title, recipientName)
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val invalidRecipientMsg = stringResource(R.string.inventory_share_picker_invalid_recipient)
    val shareFailedMsg = stringResource(R.string.inventory_share_failed)
    val subtreeLoadFailedMsg = stringResource(R.string.inventory_share_subtree_load_failed)

    var currentFolderId by remember(inv.rootId) { mutableStateOf(inv.rootId) }
    var searchQuery by remember { mutableStateOf("") }
    var loadingFolder by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var inlineFeedback by remember { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
    var pendingTarget by remember { mutableStateOf<InventoryTarget?>(null) }

    val recipientEligible = InventorySharePickerLogic.canOpenForRecipient(
        isConnected = isConnected,
        selfId = selfId,
        recipientId = recipientId,
    )
    val guardMessage = when {
        !isConnected -> disconnectedMsg
        recipientId == Messages.NULL_UUID || recipientId == selfId -> invalidRecipientMsg
        else -> null
    }

    val activeFolderId = InventorySharePickerLogic.resolveActiveFolderId(inv, currentFolderId)

    LaunchedEffect(activeFolderId, refreshNonce, isConnected) {
        if (!isConnected) return@LaunchedEffect
        val folderId = activeFolderId ?: return@LaunchedEffect
        val shouldFetch = refreshNonce > 0 || folderId !in inv.loaded
        if (!shouldFetch) return@LaunchedEffect
        loadingFolder = true
        try {
            onFetchFolder(folderId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best-effort folder load; empty state remains actionable.
        } finally {
            loadingFolder = false
        }
    }

    val visible = remember(inv, activeFolderId, searchQuery) {
        if (activeFolderId == null) {
            InventoryVisibleEntries(isGlobalSearch = false, folders = emptyList(), items = emptyList())
        } else {
            InventorySharePickerLogic.filterEntries(inv, activeFolderId, searchQuery)
        }
    }
    val breadcrumbs = remember(inv, activeFolderId) {
        if (activeFolderId == null) emptyList() else BuildStudioTextureLogic.breadcrumbPath(inv, activeFolderId)
    }
    val parentFolderId = activeFolderId?.let { inv.folders[it]?.parentId }

    fun dispatchItemShare(item: InventoryItem) {
        if (guardMessage != null) {
            inlineFeedback = AsyncActionFeedback.Error(guardMessage)
            return
        }
        val eval = InventorySharePickerLogic.evaluateItem(inv, item)
        if (!eval.canShare) {
            inlineFeedback = AsyncActionFeedback.Error(eval.blockedReason ?: shareFailedMsg)
            return
        }
        sending = true
        try {
            onShareItem(item.id, recipientId, recipientName)
            val successMsg = context.getString(R.string.inventory_share_success, item.name, recipientName)
            onReportFeedback(successMsg, false)
            onDismiss()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: shareFailedMsg
            inlineFeedback = AsyncActionFeedback.Error(msg)
            onReportFeedback(msg, true)
        } finally {
            sending = false
        }
    }

    fun dispatchFolderShare(folder: InventoryFolder) {
        if (guardMessage != null) {
            inlineFeedback = AsyncActionFeedback.Error(guardMessage)
            return
        }
        val eval = InventorySharePickerLogic.evaluateFolder(inv, folder)
        if (!eval.canShare) {
            inlineFeedback = AsyncActionFeedback.Error(eval.blockedReason ?: shareFailedMsg)
            return
        }
        scope.launch {
            sending = true
            try {
                onShareFolder(folder.id, recipientId, recipientName)
                val successMsg = context.getString(R.string.inventory_share_success, folder.name, recipientName)
                onReportFeedback(successMsg, false)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: shareFailedMsg
                inlineFeedback = AsyncActionFeedback.Error(msg)
                onReportFeedback(msg, true)
            } finally {
                sending = false
            }
        }
    }

    // Confirmation dialog for no-copy items or any folder target (with unloaded subtree prefetch).
    pendingTarget?.let { target ->
        when (target) {
            is InventoryTarget.Item -> {
                val eval = remember(inv, target.item) {
                    InventorySharePickerLogic.evaluateItem(inv, target.item)
                }
                val blocked = guardMessage ?: eval.blockedReason
                ThemedDialog(
                    title = stringResource(R.string.inventory_share_nocopy_title),
                    onDismissRequest = { if (!sending) pendingTarget = null },
                    confirmButton = {
                        ThemedButton(
                            enabled = blocked == null && !sending,
                            onClick = {
                                pendingTarget = null
                                dispatchItemShare(target.item)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_share_picker_nocopy_confirm"),
                        ) {
                            Text(stringResource(R.string.inventory_share_nocopy_confirm))
                        }
                    },
                    dismissButton = {
                        ThemedButton(
                            enabled = !sending,
                            onClick = { pendingTarget = null },
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_share_picker_confirm_cancel"),
                        ) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                ) {
                    if (blocked != null) {
                        ThemedInlineStatusBanner(
                            message = blocked,
                            tone = StatusBadgeTone.ERROR,
                            liveRegionMode = LiveRegionMode.Assertive,
                            modifier = Modifier.testTag("inventory_share_picker_confirm_blocked"),
                        )
                    } else {
                        Text(
                            text = stringResource(
                                R.string.inventory_share_nocopy_body,
                                target.item.name,
                                recipientName,
                            ),
                            modifier = Modifier.testTag("inventory_share_picker_nocopy_body"),
                        )
                    }
                }
            }

            is InventoryTarget.Folder -> {
                val eval = remember(inv, target.folder) {
                    InventorySharePickerLogic.evaluateFolder(inv, target.folder)
                }
                var subtreeLoadInProgress by remember(target.id) { mutableStateOf(false) }
                var subtreeLoadError by remember(target.id) { mutableStateOf<String?>(null) }

                LaunchedEffect(target.id, eval.hasUnloadedSubtree, isConnected) {
                    if (isConnected && eval.hasUnloadedSubtree && subtreeLoadError == null) {
                        subtreeLoadInProgress = true
                        try {
                            onFetchSubtree(target.folder.id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            subtreeLoadError = e.message ?: subtreeLoadFailedMsg
                        } finally {
                            subtreeLoadInProgress = false
                        }
                    }
                }

                val isVerifying =
                    subtreeLoadInProgress || (isConnected && eval.hasUnloadedSubtree && subtreeLoadError == null)
                val blocked = when {
                    guardMessage != null -> guardMessage
                    subtreeLoadError != null -> subtreeLoadError
                    !eval.canShare -> eval.blockedReason ?: shareFailedMsg
                    else -> null
                }
                val showNoCopyWarning = !isVerifying && blocked == null && eval.requiresNoCopyConfirm

                ThemedDialog(
                    title = stringResource(
                        if (showNoCopyWarning) {
                            R.string.inventory_share_nocopy_title
                        } else {
                            R.string.inventory_share_picker_folder_confirm_title
                        },
                    ),
                    onDismissRequest = { if (!sending) pendingTarget = null },
                    confirmButton = {
                        ThemedButton(
                            enabled = !isVerifying && blocked == null && !sending && recipientEligible,
                            onClick = {
                                pendingTarget = null
                                dispatchFolderShare(target.folder)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_share_picker_folder_confirm"),
                        ) {
                            Text(
                                stringResource(
                                    if (showNoCopyWarning) {
                                        R.string.inventory_share_nocopy_confirm
                                    } else {
                                        R.string.inventory_share_picker_folder_confirm_action
                                    },
                                ),
                            )
                        }
                    },
                    dismissButton = {
                        ThemedButton(
                            enabled = !sending,
                            onClick = { pendingTarget = null },
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_share_picker_confirm_cancel"),
                        ) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                ) {
                    when {
                        isVerifying -> {
                            Text(
                                text = stringResource(R.string.inventory_share_verifying_subfolders),
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .linkpointPoliteStatus()
                                    .testTag("inventory_share_picker_verifying"),
                            )
                        }

                        blocked != null -> {
                            ThemedInlineStatusBanner(
                                message = blocked,
                                tone = StatusBadgeTone.ERROR,
                                liveRegionMode = LiveRegionMode.Assertive,
                                modifier = Modifier.testTag("inventory_share_picker_confirm_blocked"),
                            )
                        }

                        showNoCopyWarning -> {
                            Text(
                                text = stringResource(
                                    R.string.inventory_share_nocopy_body,
                                    target.folder.name,
                                    recipientName,
                                ),
                                modifier = Modifier.testTag("inventory_share_picker_nocopy_body"),
                            )
                        }

                        else -> {
                            Text(
                                text = stringResource(
                                    R.string.inventory_share_picker_folder_confirm_body,
                                    target.folder.name,
                                    recipientName,
                                ),
                                modifier = Modifier.testTag("inventory_share_picker_folder_body"),
                            )
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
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
                    .testTag("inventory_share_picker_close"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.inventory_share_picker_close_cd),
                    tint = cs.onSurfaceVariant,
                )
            }
        }

        if (guardMessage != null) {
            LinkpointInlineStatusBanner(
                feedback = AsyncActionFeedback.Error(guardMessage),
                testTag = "inventory_share_picker_guard_banner",
            )
        } else {
            LinkpointInlineStatusBanner(
                feedback = inlineFeedback,
                onDismiss = { inlineFeedback = AsyncActionFeedback.Idle },
                testTag = "inventory_share_picker_feedback_banner",
            )
        }

        ThemedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text(stringResource(R.string.inventory_share_picker_search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .then(searchFieldModifier)
                .testTag("inventory_share_picker_search"),
        )

        if (!visible.isGlobalSearch && activeFolderId != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (activeFolderId != inv.rootId) {
                    ThemedIconButton(
                        onClick = { currentFolderId = parentFolderId ?: inv.rootId },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_share_picker_up"),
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
                    enabled = isConnected,
                    onClick = { refreshNonce++ },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_share_picker_refresh"),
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
                    text = stringResource(R.string.inventory_share_picker_empty),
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
                    .testTag("inventory_share_picker_list"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible.folders, key = { "folder_${it.id}" }) { folder ->
                    val folderEval = remember(inv, folder) {
                        InventorySharePickerLogic.evaluateFolder(inv, folder)
                    }
                    Surface(
                        color = cs.surfaceContainerLow,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_share_picker_folder_${folder.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(role = Role.Button) {
                                        performUiAudio(UiInteractionSound.BUTTON_TAP)
                                        currentFolderId = folder.id
                                        searchQuery = ""
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = cs.primary,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!folderEval.canShare && folderEval.blockedReason != null) {
                                        Text(
                                            text = folderEval.blockedReason,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            ThemedIconButton(
                                enabled = !sending && recipientEligible,
                                onClick = {
                                    if (folderEval.canShare) {
                                        inlineFeedback = AsyncActionFeedback.Idle
                                        pendingTarget = InventoryTarget.Folder(folder)
                                    } else {
                                        inlineFeedback = AsyncActionFeedback.Error(
                                            folderEval.blockedReason ?: shareFailedMsg,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("inventory_share_picker_share_folder_${folder.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = stringResource(
                                        R.string.inventory_share_picker_folder_share_cd,
                                        folder.name,
                                    ),
                                    tint = if (folderEval.canShare && recipientEligible) {
                                        cs.primary
                                    } else {
                                        cs.onSurfaceVariant.copy(alpha = 0.45f)
                                    },
                                )
                            }
                        }
                    }
                }

                items(visible.items, key = { "item_${it.id}" }) { item ->
                    val itemEval = remember(inv, item) {
                        InventorySharePickerLogic.evaluateItem(inv, item)
                    }
                    val actionable = itemEval.canShare && recipientEligible && !sending
                    Surface(
                        color = if (itemEval.canShare) cs.surfaceContainerHigh else cs.surfaceContainerLow,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(
                            1.dp,
                            cs.outlineVariant.copy(alpha = if (itemEval.canShare) 0.45f else 0.25f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(enabled = !sending, role = Role.Button) {
                                performUiAudio(UiInteractionSound.BUTTON_TAP)
                                if (guardMessage != null) {
                                    inlineFeedback = AsyncActionFeedback.Error(guardMessage)
                                } else if (!itemEval.canShare) {
                                    inlineFeedback = AsyncActionFeedback.Error(
                                        itemEval.blockedReason ?: shareFailedMsg,
                                    )
                                } else if (itemEval.requiresNoCopyConfirm) {
                                    inlineFeedback = AsyncActionFeedback.Idle
                                    pendingTarget = InventoryTarget.Item(item)
                                } else {
                                    inlineFeedback = AsyncActionFeedback.Idle
                                    dispatchItemShare(item)
                                }
                            }
                            .testTag("inventory_share_picker_item_${item.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = sharePickerIconForAssetType(item.assetType),
                                contentDescription = null,
                                tint = if (actionable) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.55f),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (itemEval.canShare) cs.onSurface else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = itemEval.blockedReason
                                        ?: InventoryActionLogic.permissionSummary(item),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (itemEval.canShare) cs.onSurfaceVariant else cs.error,
                                    maxLines = 2,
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

private fun sharePickerIconForAssetType(assetType: Int): ImageVector = when (assetType) {
    InventoryActionLogic.ASSET_TEXTURE -> Icons.Filled.Image
    InventoryActionLogic.ASSET_MATERIAL -> Icons.Filled.Layers
    InventoryActionLogic.ASSET_LANDMARK -> Icons.Filled.Place
    InventoryActionLogic.ASSET_NOTECARD -> Icons.Filled.Description
    else -> Icons.Filled.Inventory2
}
