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
import androidx.compose.material.icons.filled.Clear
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
import androidx.compose.ui.platform.LocalConfiguration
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
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/** Validation result for a candidate inventory item or folder inside [InventorySharePickerSheet]. */
internal data class InventoryShareCandidateEvaluation(
    val canShare: Boolean,
    val requiresNoCopyConfirm: Boolean,
    val hasUnloadedSubtree: Boolean,
    val blockedReason: InventoryShareBlockedReason?,
)

/** Validation result for a candidate inventory item inside [GroupNoticeAttachmentPickerSheet]. */
internal data class GroupNoticeAttachmentEvaluation(
    val canAttach: Boolean,
    val blockedReason: String?,
)

/** Row-level item eligibility projection for the shared [InventoryPickerBrowserContent]. */
internal data class InventoryPickerItemPresentation(
    val isEligible: Boolean,
    val blockedReason: String?,
)

/** Row-level folder action projection for the shared [InventoryPickerBrowserContent]. */
internal data class InventoryPickerFolderAction(
    val canTrigger: Boolean,
    val enabled: Boolean,
    val blockedReason: String?,
    val contentDescription: String,
    val onClick: () -> Unit,
)

/** Row-level trailing item action projection for [InventoryPickerBrowserContent] (e.g. explicit Share button). */
internal data class InventoryPickerItemAction(
    val canTrigger: Boolean,
    val enabled: Boolean,
    val contentDescription: String,
    val onClick: () -> Unit,
)

/**
 * Pure, JVM-testable filtering and validation logic for [InventorySharePickerSheet] and
 * [GroupNoticeAttachmentPickerSheet].
 */
internal object InventorySharePickerLogic {
    /** True when the picker is allowed to send inventory offers to [recipientId]. */
    fun canOpenForRecipient(
        isConnected: Boolean,
        selfId: UUID?,
        recipientId: UUID,
        rlvaAllowsShare: Boolean = true,
    ): Boolean = isConnected && rlvaAllowsShare && recipientId != Messages.NULL_UUID && recipientId != selfId

    /** Resolves direct child folders and direct items inside [currentFolderId] without scanning other folders. */
    fun browseFolderEntries(
        state: InventoryState,
        currentFolderId: UUID,
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries = InventoryVisibleEntries(
        isGlobalSearch = false,
        folders = InventoryActionLogic.directChildren(state, currentFolderId, locale),
        items = state.items[currentFolderId].orEmpty()
            .sortedWith(InventoryActionLogic.itemNameComparator(locale = locale)),
    )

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
     * Resolves visible folders and items for inventory pickers:
     * - When [query] is blank, shows direct child folders and direct items inside [currentFolderId].
     * - When [query] is non-blank, searches across loaded personal inventory folders and items
     *   (excluding root, Library, Trash, and Current Outfit subtrees).
     */
    fun filterEntries(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries {
        val trimmed = query.trim()
        return if (trimmed.isEmpty()) {
            browseFolderEntries(state, currentFolderId, locale = locale)
        } else {
            val trashId = state.trashFolderId()
            val matchingFolders = ArrayList<InventoryFolder>()
            for (folder in state.folders.values) {
                if (folder.id == state.rootId ||
                    state.isLibraryFolder(folder.id) ||
                    folder.id == trashId ||
                    state.isFolderInTrash(folder.id) ||
                    state.isCurrentOutfitFolder(folder.id)
                ) {
                    continue
                }
                if (folder.name.contains(trimmed, ignoreCase = true)) {
                    val _ = matchingFolders.add(folder)
                }
            }
            if (matchingFolders.size > 1) {
                matchingFolders.sortWith(InventoryActionLogic.folderNameComparator(locale = locale))
            }

            val matchingItems = ArrayList<InventoryItem>()
            for ((folderId, list) in state.items.entries) {
                if (folderId == trashId ||
                    state.isFolderInTrash(folderId) ||
                    state.isLibraryFolder(folderId) ||
                    state.isCurrentOutfitFolder(folderId)
                ) {
                    continue
                }
                val isKnownPersonalFolder = folderId in state.folders
                for (i in 0 until list.size) {
                    val item = list[i]
                    if (!isKnownPersonalFolder || item.parentId != folderId) {
                        if (state.isLibraryItem(item) ||
                            state.isItemInTrash(item) ||
                            state.isItemInCurrentOutfit(item)
                        ) {
                            continue
                        }
                    }
                    if (item.name.contains(trimmed, ignoreCase = true) ||
                        item.description.contains(trimmed, ignoreCase = true)
                    ) {
                        val _ = matchingItems.add(item)
                    }
                }
            }
            if (matchingItems.size > 1) {
                matchingItems.sortWith(InventoryActionLogic.itemNameComparator(locale = locale))
            }
            InventoryVisibleEntries(
                isGlobalSearch = true,
                folders = matchingFolders,
                items = matchingItems,
            )
        }
    }

    /** Runs [filterEntries] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun filterEntriesOffMainThread(
        state: InventoryState,
        currentFolderId: UUID,
        query: String,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): InventoryVisibleEntries = withContext(dispatcher) {
        filterEntries(
            state = state,
            currentFolderId = currentFolderId,
            query = query,
            locale = locale,
        )
    }

    /** Evaluates whether [item] can be attached to a group notice using [InventoryActionLogic] rules. */
    fun evaluateGroupNoticeAttachment(
        state: InventoryState,
        item: InventoryItem,
    ): GroupNoticeAttachmentEvaluation {
        val blockedReason = InventoryActionLogic.groupNoticeAttachmentValidationError(state, item)
        return GroupNoticeAttachmentEvaluation(
            canAttach = blockedReason == null,
            blockedReason = blockedReason,
        )
    }

    /** Evaluates whether [item] can be offered to another resident using [InventoryActionLogic] rules. */
    fun evaluateItem(
        state: InventoryState,
        item: InventoryItem,
        rlvaAllowsShare: Boolean = true,
    ): InventoryShareCandidateEvaluation {
        val target = InventoryTarget.Item(item)
        val caps = InventoryActionLogic.capabilitiesFor(state, target, rlvaAllowsShare = rlvaAllowsShare)
        val validationError = InventoryActionLogic.shareValidationError(state, target, rlvaAllowsShare = rlvaAllowsShare)
        val canGive = InventoryActionLogic.canGiveItem(item)
        val blockedReason = validationError
            ?: if (!canGive) {
                if (item.isLink) {
                    InventoryShareBlockedReason.LINK_ITEM
                } else {
                    InventoryShareBlockedReason.NON_TRANSFERABLE_ITEM
                }
            } else if (!caps.canShare) {
                InventoryShareBlockedReason.ITEM_CANNOT_BE_SHARED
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
        rlvaAllowsShare: Boolean = true,
    ): InventoryShareCandidateEvaluation {
        val target = InventoryTarget.Folder(folder)
        val caps = InventoryActionLogic.capabilitiesFor(state, target, rlvaAllowsShare = rlvaAllowsShare)
        val validationError = InventoryActionLogic.shareValidationError(state, target, rlvaAllowsShare = rlvaAllowsShare)
        val blockedReason = validationError
            ?: if (!caps.canShare) {
                InventoryShareBlockedReason.FOLDER_CANNOT_BE_SHARED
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
    val crawlProgress by session.inventoryCrawlProgress.collectAsState()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val rlvaAllowsShare = remember(rlvaEnabled, rlvaRestrictions, target.recipientId) {
        !rlvaEnabled || session.rlva.canShare(target.recipientId)
    }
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
            rlvaAllowsShare = rlvaAllowsShare,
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
            isCrawling = crawlProgress.isCrawling,
        )
    }
}

/**
 * Modal bottom sheet backed by `session.inventory` for picking a single Copy + Transfer inventory
 * item to attach to a group notice from [PostGroupNoticeDialog].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupNoticeAttachmentPickerSheet(
    host: ViewerHost,
    onSelectItem: (InventoryItem) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val inv by session.inventory.collectAsState()
    val crawlProgress by session.inventoryCrawlProgress.collectAsState()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.group_notice_attachment_picker_title)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = title,
        modifier = modifier.testTag("group_notice_attachment_picker_sheet"),
    ) {
        GroupNoticeAttachmentPickerSheetContent(
            inv = inv,
            isConnected = isConnected,
            onFetchFolder = { folderId -> session.fetchInventoryFolder(folderId) },
            onSelectItem = onSelectItem,
            onDismiss = onDismiss,
            searchFieldModifier = Modifier.worldTextInputFocus(host.worldInput),
            isCrawling = crawlProgress.isCrawling,
        )
    }
}

@Composable
internal fun GroupNoticeAttachmentPickerSheetContent(
    inv: InventoryState,
    isConnected: Boolean,
    onFetchFolder: suspend (UUID) -> Unit,
    onSelectItem: (InventoryItem) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    searchFieldModifier: Modifier = Modifier,
    isCrawling: Boolean = false,
) {
    var inlineFeedback by remember { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
    val title = stringResource(R.string.group_notice_attachment_picker_title)
    val closeCd = stringResource(R.string.group_notice_attachment_picker_close_cd)
    val copyTransferRequiredMsg = stringResource(R.string.inventory_share_group_notice_copy_transfer_required)

    InventoryPickerBrowserContent(
        inv = inv,
        isConnected = isConnected,
        isCrawling = isCrawling,
        title = title,
        closeContentDescription = closeCd,
        testTagPrefix = "group_notice_attachment_picker",
        guardMessage = null,
        inlineFeedback = inlineFeedback,
        onDismissInlineFeedback = { inlineFeedback = AsyncActionFeedback.Idle },
        onFetchFolder = onFetchFolder,
        onDismiss = onDismiss,
        itemActionEnabled = true,
        evaluateItem = { item ->
            val eval = InventorySharePickerLogic.evaluateGroupNoticeAttachment(inv, item)
            InventoryPickerItemPresentation(
                isEligible = eval.canAttach,
                blockedReason = eval.blockedReason,
            )
        },
        onItemClick = { item ->
            val eval = InventorySharePickerLogic.evaluateGroupNoticeAttachment(inv, item)
            if (eval.canAttach) {
                inlineFeedback = AsyncActionFeedback.Idle
                onSelectItem(item)
                onDismiss()
            } else {
                inlineFeedback = AsyncActionFeedback.Error(
                    eval.blockedReason ?: copyTransferRequiredMsg,
                )
            }
        },
        folderActionFor = null,
        modifier = modifier,
        searchFieldModifier = searchFieldModifier,
    )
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
    isCrawling: Boolean = false,
    rlvaAllowsShare: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.inventory_share_picker_title, recipientName)
    val closeCd = stringResource(R.string.inventory_share_picker_close_cd)
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val invalidRecipientMsg = stringResource(R.string.inventory_share_picker_invalid_recipient)
    val rlvaBlockedMsg = stringResource(R.string.core_notice_rlva_share_restricted)
    val shareFailedMsg = stringResource(R.string.inventory_share_failed)
    val subtreeLoadFailedMsg = stringResource(R.string.inventory_share_subtree_load_failed)

    var sending by remember { mutableStateOf(false) }
    var inlineFeedback by remember { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
    var pendingTarget by remember { mutableStateOf<InventoryTarget?>(null) }

    val recipientEligible = InventorySharePickerLogic.canOpenForRecipient(
        isConnected = isConnected,
        selfId = selfId,
        recipientId = recipientId,
        rlvaAllowsShare = rlvaAllowsShare,
    )
    val guardMessage = when {
        !isConnected -> disconnectedMsg
        recipientId == Messages.NULL_UUID || recipientId == selfId -> invalidRecipientMsg
        !rlvaAllowsShare -> rlvaBlockedMsg
        else -> null
    }

    fun dispatchItemShare(item: InventoryItem) {
        if (guardMessage != null) {
            inlineFeedback = AsyncActionFeedback.Error(guardMessage)
            return
        }
        val eval = InventorySharePickerLogic.evaluateItem(inv, item, rlvaAllowsShare = rlvaAllowsShare)
        if (!eval.canShare) {
            inlineFeedback = AsyncActionFeedback.Error(
                eval.blockedReason?.let { context.getString(it.messageResId) } ?: shareFailedMsg,
            )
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
        val eval = InventorySharePickerLogic.evaluateFolder(inv, folder, rlvaAllowsShare = rlvaAllowsShare)
        if (!eval.canShare) {
            inlineFeedback = AsyncActionFeedback.Error(
                eval.blockedReason?.let { context.getString(it.messageResId) } ?: shareFailedMsg,
            )
            return
        }
        scope.launch {
            sending = true
            inlineFeedback = AsyncActionFeedback.Running(
                context.getString(R.string.inventory_share_picker_sending, folder.name, recipientName),
            )
            try {
                onShareFolder(folder.id, recipientId, recipientName)
                inlineFeedback = AsyncActionFeedback.Idle
                val successMsg = context.getString(R.string.inventory_share_success, folder.name, recipientName)
                onReportFeedback(successMsg, false)
                onDismiss()
            } catch (e: CancellationException) {
                inlineFeedback = AsyncActionFeedback.Idle
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: shareFailedMsg
                inlineFeedback = AsyncActionFeedback.Error(msg)
                onReportFeedback(msg, true)
            } finally {
                sending = false
            }
        }
    }

    // Confirmation dialog for any item or folder target (with unloaded subtree prefetch).
    pendingTarget?.let { target ->
        when (target) {
            is InventoryTarget.Item -> {
                val eval = remember(inv, target.item, rlvaAllowsShare) {
                    InventorySharePickerLogic.evaluateItem(inv, target.item, rlvaAllowsShare = rlvaAllowsShare)
                }
                val blocked = guardMessage ?: eval.blockedReason?.let { stringResource(it.messageResId) }
                val showNoCopyWarning = blocked == null && eval.requiresNoCopyConfirm
                ThemedDialog(
                    title = stringResource(
                        if (showNoCopyWarning) {
                            R.string.inventory_share_nocopy_title
                        } else {
                            R.string.inventory_share_picker_item_confirm_title
                        },
                    ),
                    onDismissRequest = { if (!sending) pendingTarget = null },
                    canDismiss = !sending,
                    confirmButton = {
                        ThemedButton(
                            enabled = blocked == null && !sending && recipientEligible,
                            onClick = {
                                pendingTarget = null
                                dispatchItemShare(target.item)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(
                                    if (showNoCopyWarning) {
                                        "inventory_share_picker_nocopy_confirm"
                                    } else {
                                        "inventory_share_picker_item_confirm"
                                    },
                                ),
                        ) {
                            Text(
                                stringResource(
                                    if (showNoCopyWarning) {
                                        R.string.inventory_share_nocopy_confirm
                                    } else {
                                        R.string.inventory_share_picker_item_confirm_action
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
                                    target.item.name,
                                    recipientName,
                                ),
                                modifier = Modifier.testTag("inventory_share_picker_nocopy_body"),
                            )
                        }

                        else -> {
                            Text(
                                text = stringResource(
                                    R.string.inventory_share_picker_item_confirm_body,
                                    target.item.name,
                                    recipientName,
                                ),
                                modifier = Modifier.testTag("inventory_share_picker_item_confirm_body"),
                            )
                        }
                    }
                }
            }

            is InventoryTarget.Folder -> {
                val eval = remember(inv, target.folder, rlvaAllowsShare) {
                    InventorySharePickerLogic.evaluateFolder(inv, target.folder, rlvaAllowsShare = rlvaAllowsShare)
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
                    !eval.canShare -> eval.blockedReason?.let { stringResource(it.messageResId) } ?: shareFailedMsg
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
                    canDismiss = !sending,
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

    InventoryPickerBrowserContent(
        inv = inv,
        isConnected = isConnected,
        isCrawling = isCrawling,
        title = title,
        closeContentDescription = closeCd,
        testTagPrefix = "inventory_share_picker",
        guardMessage = guardMessage,
        inlineFeedback = inlineFeedback,
        onDismissInlineFeedback = { inlineFeedback = AsyncActionFeedback.Idle },
        onFetchFolder = onFetchFolder,
        onDismiss = onDismiss,
        itemActionEnabled = recipientEligible && !sending,
        evaluateItem = { item ->
            val eval = InventorySharePickerLogic.evaluateItem(inv, item, rlvaAllowsShare = rlvaAllowsShare)
            InventoryPickerItemPresentation(
                isEligible = eval.canShare,
                blockedReason = eval.blockedReason?.let { context.getString(it.messageResId) },
            )
        },
        onItemClick = { item ->
            if (!sending) {
                val itemEval = InventorySharePickerLogic.evaluateItem(inv, item, rlvaAllowsShare = rlvaAllowsShare)
                inlineFeedback = AsyncActionFeedback.Error(
                    guardMessage
                        ?: itemEval.blockedReason?.let { context.getString(it.messageResId) }
                        ?: shareFailedMsg,
                )
            }
        },
        itemActionFor = { item ->
            val itemEval = InventorySharePickerLogic.evaluateItem(inv, item, rlvaAllowsShare = rlvaAllowsShare)
            InventoryPickerItemAction(
                canTrigger = itemEval.canShare && recipientEligible,
                enabled = !sending && recipientEligible,
                contentDescription = context.getString(
                    R.string.inventory_share_picker_item_share_cd,
                    item.name,
                ),
                onClick = {
                    if (guardMessage != null) {
                        inlineFeedback = AsyncActionFeedback.Error(guardMessage)
                    } else if (itemEval.canShare) {
                        inlineFeedback = AsyncActionFeedback.Idle
                        pendingTarget = InventoryTarget.Item(item)
                    } else {
                        inlineFeedback = AsyncActionFeedback.Error(
                            itemEval.blockedReason?.let { context.getString(it.messageResId) }
                                ?: shareFailedMsg,
                        )
                    }
                },
            )
        },
        folderActionFor = { folder ->
            val folderEval = InventorySharePickerLogic.evaluateFolder(inv, folder, rlvaAllowsShare = rlvaAllowsShare)
            InventoryPickerFolderAction(
                canTrigger = folderEval.canShare && recipientEligible,
                enabled = !sending && recipientEligible,
                blockedReason = if (!folderEval.canShare) {
                    folderEval.blockedReason?.let { context.getString(it.messageResId) }
                } else {
                    null
                },
                contentDescription = context.getString(
                    R.string.inventory_share_picker_folder_share_cd,
                    folder.name,
                ),
                onClick = {
                    if (folderEval.canShare) {
                        inlineFeedback = AsyncActionFeedback.Idle
                        pendingTarget = InventoryTarget.Folder(folder)
                    } else {
                        inlineFeedback = AsyncActionFeedback.Error(
                            folderEval.blockedReason?.let { context.getString(it.messageResId) }
                                ?: shareFailedMsg,
                        )
                    }
                },
            )
        },
        modifier = modifier,
        searchFieldModifier = searchFieldModifier,
    )
}

/**
 * Shared folder-browsable, off-main-thread searchable inventory browser core reused by
 * [InventorySharePickerSheetContent] (1-to-1 item/folder sharing),
 * [GroupNoticeAttachmentPickerSheetContent] (single-item group notice attachments), and
 * [NotecardAttachmentPickerSheetContent] (single-item notecard attachments).
 */
@Composable
internal fun InventoryPickerBrowserContent(
    inv: InventoryState,
    isConnected: Boolean,
    isCrawling: Boolean,
    title: String,
    closeContentDescription: String,
    testTagPrefix: String,
    guardMessage: String?,
    inlineFeedback: AsyncActionFeedback,
    onDismissInlineFeedback: () -> Unit,
    onFetchFolder: suspend (UUID) -> Unit,
    onDismiss: () -> Unit,
    itemActionEnabled: Boolean,
    evaluateItem: (InventoryItem) -> InventoryPickerItemPresentation,
    onItemClick: (InventoryItem) -> Unit,
    folderActionFor: ((InventoryFolder) -> InventoryPickerFolderAction)?,
    modifier: Modifier = Modifier,
    searchFieldModifier: Modifier = Modifier,
    itemActionFor: ((InventoryItem) -> InventoryPickerItemAction)? = null,
    iconForAssetType: (Int) -> ImageVector = ::sharePickerIconForAssetType,
    emptyFolderMessage: String? = null,
    noSearchMatchesMessage: String? = null,
    searchLabel: String? = null,
    upContentDescription: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val folderLoadFailedMsg = stringResource(R.string.inventory_share_picker_folder_load_failed)
    val defaultEmptyMsg = stringResource(R.string.inventory_share_picker_empty)
    val resolvedEmptyFolderMsg = emptyFolderMessage ?: defaultEmptyMsg
    val resolvedNoSearchMatchesMsg = noSearchMatchesMessage ?: resolvedEmptyFolderMsg
    val resolvedSearchLabel = searchLabel ?: stringResource(R.string.inventory_share_picker_search_hint)
    val resolvedUpCd = upContentDescription ?: stringResource(R.string.world_build_studio_picker_up)

    var currentFolderId by remember(inv.rootId) { mutableStateOf(inv.rootId) }
    var searchQuery by remember { mutableStateOf("") }
    var loadingFolder by remember { mutableStateOf(false) }
    var folderLoadError by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var handledRefreshNonce by remember { mutableIntStateOf(0) }
    var asyncSearchVisible by remember { mutableStateOf<InventoryVisibleEntries?>(null) }
    var lastSearchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }

    val activeFolderId = InventorySharePickerLogic.resolveActiveFolderId(inv, currentFolderId)

    LaunchedEffect(activeFolderId, refreshNonce, isConnected) {
        folderLoadError = null
        if (!isConnected) return@LaunchedEffect
        val folderId = activeFolderId ?: return@LaunchedEffect
        val isManualRefresh = refreshNonce != handledRefreshNonce
        handledRefreshNonce = refreshNonce
        val shouldFetch = isManualRefresh || folderId !in inv.loaded
        if (!shouldFetch) return@LaunchedEffect
        loadingFolder = true
        try {
            onFetchFolder(folderId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            folderLoadError = e.message?.takeIf { it.isNotBlank() } ?: folderLoadFailedMsg
        } finally {
            loadingFolder = false
        }
    }

    val trimmedQuery = searchQuery.trim()
    val isSearchMode = trimmedQuery.isNotEmpty()
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()

    val browseVisible = remember(inv, activeFolderId, isSearchMode, activeLocaleTags, defaultLocale) {
        if (isSearchMode || activeFolderId == null) {
            InventoryVisibleEntries(isGlobalSearch = false, folders = emptyList(), items = emptyList())
        } else {
            InventorySharePickerLogic.browseFolderEntries(inv, activeFolderId, locale = defaultLocale)
        }
    }

    LaunchedEffect(inv, activeFolderId, trimmedQuery, isCrawling, activeLocaleTags, defaultLocale) {
        if (trimmedQuery.isEmpty() || activeFolderId == null) {
            asyncSearchVisible = null
            lastSearchQuery = ""
            searching = false
            return@LaunchedEffect
        }
        val queryChanged = trimmedQuery != lastSearchQuery
        lastSearchQuery = trimmedQuery
        searching = true
        try {
            val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
                queryChanged = queryChanged,
                isCrawling = isCrawling,
                hasPreviousResult = asyncSearchVisible != null,
            )
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            asyncSearchVisible = InventorySharePickerLogic.filterEntriesOffMainThread(
                state = inv,
                currentFolderId = activeFolderId,
                query = trimmedQuery,
                dispatcher = Dispatchers.Default,
                locale = defaultLocale,
            )
        } finally {
            searching = false
        }
    }

    val visible = if (isSearchMode) {
        asyncSearchVisible ?: InventoryVisibleEntries(
            isGlobalSearch = true,
            folders = emptyList(),
            items = emptyList(),
        )
    } else {
        browseVisible
    }

    val breadcrumbs = remember(inv, activeFolderId) {
        if (activeFolderId == null) emptyList() else BuildStudioTextureLogic.breadcrumbPath(inv, activeFolderId)
    }
    val parentFolderId = activeFolderId?.let { inv.folders[it]?.parentId }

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
                    .testTag("${testTagPrefix}_close"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = closeContentDescription,
                    tint = cs.onSurfaceVariant,
                )
            }
        }

        if (guardMessage != null) {
            LinkpointInlineStatusBanner(
                feedback = AsyncActionFeedback.Error(guardMessage),
                testTag = "${testTagPrefix}_guard_banner",
            )
        } else {
            LinkpointInlineStatusBanner(
                feedback = inlineFeedback,
                onDismiss = onDismissInlineFeedback,
                testTag = "${testTagPrefix}_feedback_banner",
            )
        }

        ThemedTextField(
            value = searchQuery,
            onValueChange = {
                searchQuery = it
                if (it.isNotBlank()) {
                    folderLoadError = null
                }
            },
            label = { Text(resolvedSearchLabel) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    ThemedIconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("${testTagPrefix}_search_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = stringResource(R.string.inventory_share_clear_search_cd),
                        )
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .then(searchFieldModifier)
                .testTag("${testTagPrefix}_search"),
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
                            .testTag("${testTagPrefix}_up"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = resolvedUpCd,
                            tint = cs.primary,
                        )
                    }
                }
                val folderFallback = stringResource(R.string.inventory_share_picker_folder_fallback)
                val pathText = breadcrumbs.joinToString(" / ") { it.name.ifBlank { folderFallback } }
                    .ifBlank { stringResource(R.string.world_build_studio_picker_root) }
                Text(
                    text = pathText,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("${testTagPrefix}_breadcrumbs"),
                )
                ThemedIconButton(
                    enabled = isConnected,
                    onClick = { refreshNonce++ },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("${testTagPrefix}_refresh"),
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
                modifier = Modifier
                    .linkpointPoliteStatus()
                    .testTag("${testTagPrefix}_loading"),
            )
        }

        val activeFolderLoadError = folderLoadError?.takeIf { !visible.isGlobalSearch && !loadingFolder }
        if (activeFolderLoadError != null) {
            LinkpointInlineStatusBanner(
                feedback = AsyncActionFeedback.Error(activeFolderLoadError),
                onRetry = if (isConnected) {
                    { refreshNonce++ }
                } else {
                    null
                },
                testTag = "${testTagPrefix}_folder_error_banner",
            )
        }

        val searchPending = isSearchMode &&
            activeFolderId != null &&
            (searching || asyncSearchVisible == null || trimmedQuery != lastSearchQuery)
        if (visible.folders.isEmpty() && visible.items.isEmpty() && !loadingFolder && !searchPending && activeFolderLoadError == null) {
            Surface(
                color = cs.surfaceContainerLow,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (visible.isGlobalSearch) resolvedNoSearchMatchesMsg else resolvedEmptyFolderMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .padding(14.dp)
                        .testTag("${testTagPrefix}_empty_state"),
                )
            }
        } else if (visible.folders.isNotEmpty() || visible.items.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .testTag("${testTagPrefix}_list"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible.folders, key = { "folder_${it.id}" }) { folder ->
                    val folderAction = remember(inv, folder, folderActionFor) {
                        folderActionFor?.invoke(folder)
                    }
                    Surface(
                        color = cs.surfaceContainerLow,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("${testTagPrefix}_folder_${folder.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 12.dp,
                                    end = if (folderAction != null) 4.dp else 12.dp,
                                    top = 4.dp,
                                    bottom = 4.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .audioClickable(role = Role.Button) {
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
                                    if (folderAction?.blockedReason != null) {
                                        Text(
                                            text = folderAction.blockedReason,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            if (folderAction != null) {
                                ThemedIconButton(
                                    enabled = folderAction.enabled,
                                    onClick = folderAction.onClick,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_share_folder_${folder.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Share,
                                        contentDescription = folderAction.contentDescription,
                                        tint = if (folderAction.canTrigger) {
                                            cs.primary
                                        } else {
                                            cs.onSurfaceVariant.copy(alpha = 0.45f)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                items(visible.items, key = { "item_${it.id}" }) { item ->
                    val itemEval = remember(inv, item, evaluateItem) {
                        evaluateItem(item)
                    }
                    val itemAction = remember(inv, item, itemActionFor) {
                        itemActionFor?.invoke(item)
                    }
                    val actionable = itemEval.isEligible && itemActionEnabled
                    Surface(
                        color = if (itemEval.isEligible) cs.surfaceContainerHigh else cs.surfaceContainerLow,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(
                            1.dp,
                            cs.outlineVariant.copy(alpha = if (itemEval.isEligible) 0.45f else 0.25f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .then(
                                if (itemAction == null || !itemEval.isEligible) {
                                    Modifier.audioClickable(role = Role.Button) {
                                        onItemClick(item)
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .testTag("${testTagPrefix}_item_${item.id}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 12.dp,
                                    end = if (itemAction != null) 4.dp else 12.dp,
                                    top = if (itemAction != null) 4.dp else 10.dp,
                                    bottom = if (itemAction != null) 4.dp else 10.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (itemAction != null) 8.dp else 10.dp),
                        ) {
                            Icon(
                                imageVector = iconForAssetType(item.assetType),
                                contentDescription = null,
                                tint = if (actionable) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.55f),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .then(
                                        if (itemAction != null) {
                                            Modifier.padding(vertical = 6.dp)
                                        } else {
                                            Modifier
                                        },
                                    ),
                            ) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (itemEval.isEligible) cs.onSurface else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = itemEval.blockedReason
                                        ?: InventoryActionLogic.permissionSummary(item),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (itemEval.isEligible) cs.onSurfaceVariant else cs.error,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (itemAction != null) {
                                ThemedIconButton(
                                    enabled = itemAction.enabled,
                                    onClick = itemAction.onClick,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("${testTagPrefix}_share_item_${item.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Share,
                                        contentDescription = itemAction.contentDescription,
                                        tint = if (itemAction.canTrigger) {
                                            cs.primary
                                        } else {
                                            cs.onSurfaceVariant.copy(alpha = 0.45f)
                                        },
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

internal fun sharePickerIconForAssetType(assetType: Int): ImageVector = when (assetType) {
    InventoryActionLogic.ASSET_TEXTURE -> Icons.Filled.Image
    InventoryActionLogic.ASSET_MATERIAL -> Icons.Filled.Layers
    InventoryActionLogic.ASSET_LANDMARK -> Icons.Filled.Place
    InventoryActionLogic.ASSET_NOTECARD -> Icons.Filled.Description
    else -> Icons.Filled.Inventory2
}
