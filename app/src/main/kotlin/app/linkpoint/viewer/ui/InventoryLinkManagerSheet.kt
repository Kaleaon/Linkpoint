package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.BrokenLinkEntry
import app.linkpoint.core.inventory.BrokenLinkReason
import app.linkpoint.core.inventory.BrokenLinkScope
import app.linkpoint.core.inventory.InventoryLinkScanner
import app.linkpoint.core.inventory.LinkBulkFailureKind
import app.linkpoint.core.inventory.LinkBulkOperationError
import app.linkpoint.core.inventory.LinkBulkOperationResult
import app.linkpoint.core.inventory.LinkBulkProgress
import app.linkpoint.core.inventory.LinkMatch
import app.linkpoint.core.model.InventoryCrawlProgress
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCheckbox
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioToggleable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointExpandableState
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.themedEnabledState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Segmented tabs inside [InventoryLinkManagerSheet]. */
enum class LinkManagerTab {
    FIND_LINKS,
    REPLACE,
    BROKEN_LINKS,
}

/** Source item or folder descriptor passed into [InventoryLinkManagerSheet]. */
data class LinkManagerSource(
    val targetId: UUID,
    val displayName: String,
    val folderBreadcrumb: String,
    val isFolder: Boolean = false,
    val isBrokenSource: Boolean = false,
    val assetType: Int = InventoryActionLogic.ASSET_CLOTHING,
)

/** Launch configuration for opening [InventoryLinkManagerSheet] from menus, actions, or notices. */
data class LinkManagerLaunchRequest(
    val initialTab: LinkManagerTab = LinkManagerTab.FIND_LINKS,
    val source: LinkManagerSource? = null,
    val initialBrokenScope: BrokenLinkScope = BrokenLinkScope.MY_OUTFITS,
)

private enum class LinkManagerPickerMode {
    SOURCE,
    REPLACEMENT,
}

internal enum class LinkBulkAttemptMode {
    DELETE,
    REPLACE,
}

internal data class LinkBulkAttempt(
    val mode: LinkBulkAttemptMode,
    val linkIds: List<UUID>,
    val replacementTargetId: UUID? = null,
)

private data class PickerScanResult(
    val items: List<Pair<InventoryItem, String>> = emptyList(),
    val totalMatchCount: Int = 0,
)

private const val PICKER_MAX_RESULTS: Int = 200

private val LinkManagerUuidSetSaver = listSaver<Set<UUID>, String>(
    save = { set -> set.map(UUID::toString) },
    restore = { saved -> saved.mapNotNullTo(LinkedHashSet()) { runCatching { UUID.fromString(it) }.getOrNull() } },
)

private val LinkManagerNullableUuidSaver: Saver<UUID?, Any> = Saver(
    save = { uuid -> uuid?.toString() ?: "" },
    restore = { saved ->
        (saved as? String)?.takeIf { it.isNotEmpty() }?.let { raw ->
            runCatching { UUID.fromString(raw) }.getOrNull()
        }
    },
)

private val LinkManagerNullableUuidListSaver: Saver<List<UUID>?, Any> = Saver(
    save = { list -> list?.map(UUID::toString) ?: false },
    restore = { saved ->
        val rawList = saved as? List<*> ?: return@Saver null
        rawList.mapNotNull { entry ->
            (entry as? String)?.let { raw -> runCatching { UUID.fromString(raw) }.getOrNull() }
        }
    },
)

internal val LinkManagerSourceSaver: Saver<LinkManagerSource?, Any> = Saver(
    save = { src ->
        if (src == null) {
            emptyList<Any>()
        } else {
            listOf(
                src.targetId.toString(),
                src.displayName,
                src.folderBreadcrumb,
                src.isFolder,
                src.isBrokenSource,
                src.assetType,
            )
        }
    },
    restore = { saved ->
        val list = saved as? List<*> ?: return@Saver null
        if (list.size < 6) return@Saver null
        val targetIdStr = list[0] as? String ?: return@Saver null
        val targetId = runCatching { UUID.fromString(targetIdStr) }.getOrNull() ?: return@Saver null
        val displayName = list[1] as? String ?: return@Saver null
        val folderBreadcrumb = list[2] as? String ?: return@Saver null
        val isFolder = list[3] as? Boolean ?: return@Saver null
        val isBrokenSource = list[4] as? Boolean ?: return@Saver null
        val assetType = (list[5] as? Number)?.toInt() ?: return@Saver null
        LinkManagerSource(
            targetId = targetId,
            displayName = displayName,
            folderBreadcrumb = folderBreadcrumb,
            isFolder = isFolder,
            isBrokenSource = isBrokenSource,
            assetType = assetType,
        )
    },
)

internal val LinkManagerLaunchRequestSaver: Saver<LinkManagerLaunchRequest?, Any> = Saver(
    save = { req ->
        if (req == null) {
            emptyList<Any>()
        } else {
            val out = ArrayList<Any>(9)
            out.add(req.initialTab.name)
            out.add(req.initialBrokenScope.name)
            val src = req.source
            if (src == null) {
                out.add(false)
            } else {
                out.add(true)
                out.add(src.targetId.toString())
                out.add(src.displayName)
                out.add(src.folderBreadcrumb)
                out.add(src.isFolder)
                out.add(src.isBrokenSource)
                out.add(src.assetType)
            }
            out
        }
    },
    restore = { saved ->
        val list = saved as? List<*> ?: return@Saver null
        if (list.size < 3) return@Saver null
        val tabName = list[0] as? String ?: return@Saver null
        val scopeName = list[1] as? String ?: return@Saver null
        val hasSource = list[2] as? Boolean ?: return@Saver null
        val initialTab = runCatching { LinkManagerTab.valueOf(tabName) }.getOrNull() ?: return@Saver null
        val initialBrokenScope = runCatching { BrokenLinkScope.valueOf(scopeName) }.getOrNull() ?: return@Saver null
        val source = if (hasSource) {
            if (list.size < 9) return@Saver null
            val targetIdStr = list[3] as? String ?: return@Saver null
            val targetId = runCatching { UUID.fromString(targetIdStr) }.getOrNull() ?: return@Saver null
            val displayName = list[4] as? String ?: return@Saver null
            val folderBreadcrumb = list[5] as? String ?: return@Saver null
            val isFolder = list[6] as? Boolean ?: return@Saver null
            val isBrokenSource = list[7] as? Boolean ?: return@Saver null
            val assetType = (list[8] as? Number)?.toInt() ?: return@Saver null
            LinkManagerSource(
                targetId = targetId,
                displayName = displayName,
                folderBreadcrumb = folderBreadcrumb,
                isFolder = isFolder,
                isBrokenSource = isBrokenSource,
                assetType = assetType,
            )
        } else {
            null
        }
        LinkManagerLaunchRequest(
            initialTab = initialTab,
            source = source,
            initialBrokenScope = initialBrokenScope,
        )
    },
)

internal fun computeRetryableLinks(
    inv: InventoryState,
    attempt: LinkBulkAttempt,
): Pair<List<InventoryItem>, InventoryItem?> = when (attempt.mode) {
    LinkBulkAttemptMode.DELETE -> {
        val remaining = attempt.linkIds.mapNotNull { id ->
            val item = inv.findItem(id) ?: return@mapNotNull null
            if (!item.isLink || inv.isItemInTrash(item) || inv.isItemInCurrentOutfit(item) || inv.isLibraryItem(item)) {
                return@mapNotNull null
            }
            item
        }
        remaining to null
    }

    LinkBulkAttemptMode.REPLACE -> {
        val target = attempt.replacementTargetId?.let(inv::findItem)?.takeIf { !it.isLink }
        if (target == null) {
            emptyList<InventoryItem>() to null
        } else {
            val remaining = attempt.linkIds.mapNotNull { id ->
                val item = inv.findItem(id) ?: return@mapNotNull null
                if (item.assetType != InventoryActionLogic.ASSET_LINK ||
                    inv.isItemInTrash(item) ||
                    inv.isItemInCurrentOutfit(item) ||
                    inv.isLibraryItem(item)
                ) {
                    return@mapNotNull null
                }
                if (inv.linkTargetId(item) == target.id) {
                    return@mapNotNull null
                }
                item
            }
            remaining to target
        }
    }
}

/** Build a [LinkManagerSource] from an inventory item or link in [state]. */
internal fun linkManagerSourceForItem(
    state: InventoryState,
    item: InventoryItem,
    defaultRootLabel: String = "",
    defaultFolderLabel: String = "",
): LinkManagerSource {
    if (item.assetType == InventoryActionLogic.ASSET_LINK_FOLDER) {
        val linkedFolderId = state.resolveLinkedFolderId(item)
        if (linkedFolderId != null) {
            return linkManagerSourceForFolder(
                state = state,
                folderId = linkedFolderId,
                defaultRootLabel = defaultRootLabel,
                defaultFolderLabel = defaultFolderLabel,
            )
        }
        return LinkManagerSource(
            targetId = item.assetId ?: item.id,
            displayName = item.name,
            folderBreadcrumb = InventoryLinkScanner.folderBreadcrumb(state, item.parentId),
            isFolder = true,
            isBrokenSource = true,
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
        )
    }
    val resolved = if (item.isLink) state.resolveItem(item) else item
    val isBrokenLink = item.isLink && item.assetType == InventoryActionLogic.ASSET_LINK && resolved.id == item.id
    val targetId = if (item.assetType == InventoryActionLogic.ASSET_LINK) {
        state.linkTargetId(item)
    } else {
        item.id
    }
    val breadcrumb = if (isBrokenLink) {
        InventoryLinkScanner.folderBreadcrumb(state, item.parentId)
    } else {
        InventoryLinkScanner.folderBreadcrumb(state, resolved.parentId)
    }
    return LinkManagerSource(
        targetId = targetId,
        displayName = if (isBrokenLink) item.name else resolved.name.ifBlank { item.name },
        folderBreadcrumb = breadcrumb,
        isFolder = false,
        isBrokenSource = isBrokenLink,
        assetType = if (isBrokenLink) item.assetType else state.effectiveAssetType(resolved),
    )
}

/** Build a [LinkManagerSource] from an inventory folder in [state]. */
internal fun linkManagerSourceForFolder(
    state: InventoryState,
    folderId: UUID,
    defaultRootLabel: String = "",
    defaultFolderLabel: String = "",
): LinkManagerSource {
    val folder = state.folders[folderId]
    val parentBreadcrumb = folder?.parentId?.let { InventoryLinkScanner.folderBreadcrumb(state, it) } ?: defaultRootLabel
    return LinkManagerSource(
        targetId = folderId,
        displayName = folder?.name?.ifBlank { defaultFolderLabel } ?: defaultFolderLabel,
        folderBreadcrumb = parentBreadcrumb,
        isFolder = true,
        isBrokenSource = false,
        assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
    )
}

/**
 * Unified modal Link Manager bottom sheet built on [ThemedBottomSheet] with Find Links, Replace,
 * and Broken Links tabs, on-demand background scanning, and safe cancellable batch operations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventoryLinkManagerSheet(
    host: ViewerHost,
    request: LinkManagerLaunchRequest,
    onJumpToLink: (linkItem: InventoryItem) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = host.session
    val inv by session.inventory.collectAsState()
    val crawlProgress by session.inventoryCrawlProgress.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = stringResource(R.string.link_manager_title),
        modifier = modifier.testTag("inventory_link_manager_sheet"),
    ) {
        InventoryLinkManagerSheetContent(
            inv = inv,
            crawlProgress = crawlProgress,
            request = request,
            onScanRemainingFolders = { session.startInventoryCrawl(essentialOnly = false) },
            onJumpToLink = { link ->
                onDismiss()
                onJumpToLink(link)
            },
            onReplaceLinks = { links, replacement, onProgress ->
                session.replaceInventoryLinksAsync(
                    links = links,
                    replacementTarget = replacement,
                    onProgress = onProgress,
                )
            },
            onDeleteLinks = { links, onProgress ->
                session.deleteInventoryLinksAsync(
                    links = links,
                    onProgress = onProgress,
                )
            },
            onDismiss = onDismiss,
        )
    }
}

@Composable
internal fun InventoryLinkManagerSheetContent(
    inv: InventoryState,
    crawlProgress: InventoryCrawlProgress,
    request: LinkManagerLaunchRequest,
    onScanRemainingFolders: () -> Unit,
    onJumpToLink: (InventoryItem) -> Unit,
    onReplaceLinks: suspend (
        links: List<InventoryItem>,
        replacementTarget: InventoryItem,
        onProgress: (LinkBulkProgress) -> Unit,
    ) -> LinkBulkOperationResult,
    onDeleteLinks: suspend (
        links: List<InventoryItem>,
        onProgress: (LinkBulkProgress) -> Unit,
    ) -> LinkBulkOperationResult,
    onDismiss: () -> Unit,
    scanDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    var activeTab by rememberSaveable(request) { mutableStateOf(request.initialTab) }
    var source by rememberSaveable(request, stateSaver = LinkManagerSourceSaver) { mutableStateOf(request.source) }
    var replacementItemId by rememberSaveable(request, stateSaver = LinkManagerNullableUuidSaver) { mutableStateOf<UUID?>(null) }
    val replacementItem = remember(inv, replacementItemId) { replacementItemId?.let(inv::findItem) }
    var deleteLinksOnly by rememberSaveable(request) { mutableStateOf(false) }
    var brokenScope by rememberSaveable(request) { mutableStateOf(request.initialBrokenScope) }

    var linkMatches by remember { mutableStateOf<List<LinkMatch>>(emptyList()) }
    var brokenLinks by remember { mutableStateOf<List<BrokenLinkEntry>>(emptyList()) }
    var selectedFindLinkIds by rememberSaveable(stateSaver = LinkManagerUuidSetSaver) { mutableStateOf<Set<UUID>>(emptySet()) }
    var selectedReplaceLinkIds by rememberSaveable(stateSaver = LinkManagerUuidSetSaver) { mutableStateOf<Set<UUID>>(emptySet()) }
    var selectedBrokenLinkIds by rememberSaveable(stateSaver = LinkManagerUuidSetSaver) { mutableStateOf<Set<UUID>>(emptySet()) }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var bulkProgress by remember { mutableStateOf<LinkBulkProgress?>(null) }
    var lastResult by remember { mutableStateOf<LinkBulkOperationResult?>(null) }
    var lastAttempt by remember(request) { mutableStateOf<LinkBulkAttempt?>(null) }
    var pendingDeleteConfirmIds by rememberSaveable(stateSaver = LinkManagerNullableUuidListSaver) {
        mutableStateOf<List<UUID>?>(null)
    }
    val pendingDeleteConfirmLinks = remember(inv, pendingDeleteConfirmIds) {
        pendingDeleteConfirmIds?.mapNotNull(inv::findItem)?.takeIf { it.isNotEmpty() }
    }
    var pickerMode by rememberSaveable { mutableStateOf<LinkManagerPickerMode?>(null) }

    val isRunning = activeJob?.isActive == true
    val isCrawlComplete = !crawlProgress.isCrawling &&
        inv.unloadedFolderCount == 0 &&
        InventoryActionLogic.unloadedLibraryFolderCount(inv) == 0

    // On-demand reverse-link & broken-link scan on a background dispatcher (no persistent index).
    LaunchedEffect(inv, source?.targetId, brokenScope, isCrawlComplete) {
        val currentSourceId = source?.targetId
        val (scannedMatches, scannedBroken) = withContext(scanDispatcher) {
            val matches = if (currentSourceId != null) {
                InventoryLinkScanner.findAllLinks(inv, currentSourceId)
            } else {
                emptyList()
            }
            val broken = InventoryLinkScanner.findBrokenLinks(
                state = inv,
                scope = brokenScope,
                isCrawlComplete = isCrawlComplete,
            )
            matches to broken
        }
        linkMatches = scannedMatches
        brokenLinks = scannedBroken
        val mutableMatchIds = scannedMatches.filter { it.isMutableInBulk }.mapTo(LinkedHashSet()) { it.linkItem.id }
        selectedReplaceLinkIds = if (selectedReplaceLinkIds.isEmpty()) {
            mutableMatchIds
        } else {
            val retained = selectedReplaceLinkIds.intersect(mutableMatchIds)
            retained.ifEmpty { mutableMatchIds }
        }
        selectedFindLinkIds = selectedFindLinkIds.intersect(mutableMatchIds)
        val deletableBrokenIds = scannedBroken.filter { it.isDeletableInBulk }.mapTo(LinkedHashSet()) { it.linkItem.id }
        selectedBrokenLinkIds = selectedBrokenLinkIds.intersect(deletableBrokenIds)
    }

    fun launchDelete(links: List<InventoryItem>) {
        if (isRunning || links.isEmpty()) return
        lastAttempt = LinkBulkAttempt(
            mode = LinkBulkAttemptMode.DELETE,
            linkIds = links.map { it.id },
        )
        lastResult = null
        bulkProgress = LinkBulkProgress(
            completedFolders = 0,
            totalFolders = links.map { it.parentId }.distinct().size,
            succeededCount = 0,
            skippedCount = 0,
            failedCount = 0,
        )
        activeJob = scope.launch {
            try {
                val res = onDeleteLinks(links) { progress ->
                    bulkProgress = progress
                }
                lastResult = res
            } catch (_: CancellationException) {
                val snap = bulkProgress
                lastResult = LinkBulkOperationResult(
                    succeededCount = snap?.succeededCount ?: 0,
                    skippedCount = snap?.skippedCount ?: 0,
                    failedCount = snap?.failedCount ?: 0,
                    cancelled = true,
                    affectedFolderIds = emptySet(),
                )
            } catch (e: Exception) {
                val snap = bulkProgress
                lastResult = LinkBulkOperationResult(
                    succeededCount = snap?.succeededCount ?: 0,
                    skippedCount = snap?.skippedCount ?: 0,
                    failedCount = (snap?.failedCount ?: 0) + 1,
                    cancelled = false,
                    affectedFolderIds = emptySet(),
                    errors = listOf(
                        LinkBulkOperationError(
                            kind = LinkBulkFailureKind.UNEXPECTED_DELETE_FAILED,
                            detail = e.message?.takeIf { it.isNotBlank() },
                        ),
                    ),
                )
            } finally {
                bulkProgress = null
                activeJob = null
            }
        }
    }

    fun launchReplace(links: List<InventoryItem>, target: InventoryItem) {
        if (isRunning || links.isEmpty()) return
        lastAttempt = LinkBulkAttempt(
            mode = LinkBulkAttemptMode.REPLACE,
            linkIds = links.map { it.id },
            replacementTargetId = target.id,
        )
        lastResult = null
        bulkProgress = LinkBulkProgress(
            completedFolders = 0,
            totalFolders = links.map { it.parentId }.distinct().size,
            succeededCount = 0,
            skippedCount = 0,
            failedCount = 0,
        )
        activeJob = scope.launch {
            try {
                val res = onReplaceLinks(links, target) { progress ->
                    bulkProgress = progress
                }
                lastResult = res
            } catch (_: CancellationException) {
                val snap = bulkProgress
                lastResult = LinkBulkOperationResult(
                    succeededCount = snap?.succeededCount ?: 0,
                    skippedCount = snap?.skippedCount ?: 0,
                    failedCount = snap?.failedCount ?: 0,
                    cancelled = true,
                    affectedFolderIds = emptySet(),
                )
            } catch (e: Exception) {
                val snap = bulkProgress
                lastResult = LinkBulkOperationResult(
                    succeededCount = snap?.succeededCount ?: 0,
                    skippedCount = snap?.skippedCount ?: 0,
                    failedCount = (snap?.failedCount ?: 0) + 1,
                    cancelled = false,
                    affectedFolderIds = emptySet(),
                    errors = listOf(
                        LinkBulkOperationError(
                            kind = LinkBulkFailureKind.UNEXPECTED_REPLACE_FAILED,
                            detail = e.message?.takeIf { it.isNotBlank() },
                        ),
                    ),
                )
            } finally {
                bulkProgress = null
                activeJob = null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("link_manager_content"),
    ) {
        // 1. Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.link_manager_title),
                style = MaterialTheme.typography.titleLarge,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .linkpointHeading(),
            )
            ThemedIconButton(
                onClick = {
                    activeJob?.cancel()
                    onDismiss()
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("link_manager_close"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.link_manager_close_cd),
                    tint = cs.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))

        // 2. Three-option Segmented Tab Bar
        LinkManagerSegmentedTabs(
            activeTab = activeTab,
            findCount = if (source != null) linkMatches.size else null,
            brokenCount = brokenLinks.size,
            onSelectTab = { activeTab = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )

        // 3. Inline Warning Banner when InventoryState.unloadedFolderCount > 0
        if (inv.unloadedFolderCount > 0) {
            UnloadedFoldersBanner(
                unloadedCount = inv.unloadedFolderCount,
                crawlProgress = crawlProgress,
                onScanRemaining = onScanRemainingFolders,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
            )
        }

        // 4. Bulk Operation Progress / Result Status Banner
        bulkProgress?.let { progress ->
            LinkManagerProgressBanner(
                progress = progress,
                onCancel = { activeJob?.cancel() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
            )
        }
        if (bulkProgress == null) {
            lastResult?.let { result ->
                val retryPlan = remember(inv, lastAttempt, result) {
                    val attempt = lastAttempt
                    if (attempt != null && (result.failedCount > 0 || result.cancelled)) {
                        computeRetryableLinks(inv, attempt)
                    } else {
                        emptyList<InventoryItem>() to null
                    }
                }
                val retryLinks = retryPlan.first
                val retryTarget = retryPlan.second
                val retryAction: (() -> Unit)? = when {
                    isRunning || retryLinks.isEmpty() -> null

                    lastAttempt?.mode == LinkBulkAttemptMode.DELETE -> {
                        { launchDelete(retryLinks) }
                    }

                    lastAttempt?.mode == LinkBulkAttemptMode.REPLACE && retryTarget != null -> {
                        { launchReplace(retryLinks, retryTarget) }
                    }

                    else -> null
                }
                LinkManagerResultBanner(
                    result = result,
                    onRetryFailed = retryAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 10.dp),
                )
            }
        }

        // 5. Tab Content Body
        when (activeTab) {
            LinkManagerTab.FIND_LINKS -> {
                val mutableMatches = remember(linkMatches) { linkMatches.filter { it.isMutableInBulk } }
                val selectedFindLinks = remember(mutableMatches, selectedFindLinkIds) {
                    mutableMatches.filter { it.linkItem.id in selectedFindLinkIds }.map { it.linkItem }
                }

                val density = LocalLinkpointLook.current.densityTokens
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 420.dp)
                        .padding(horizontal = density.screenPadding),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    item(key = "find_source_card") {
                        LinkManagerItemCard(
                            label = stringResource(R.string.link_manager_source_item),
                            title = source?.displayName ?: stringResource(R.string.link_manager_choose_source),
                            subtitle = source?.let { src ->
                                if (src.isBrokenSource) {
                                    pluralStringResource(R.plurals.link_manager_source_broken_summary, linkMatches.size, linkMatches.size)
                                } else {
                                    pluralStringResource(R.plurals.link_manager_source_summary, linkMatches.size, src.folderBreadcrumb, linkMatches.size)
                                }
                            } ?: stringResource(R.string.link_manager_empty_find_no_source),
                            isFolder = source?.isFolder == true,
                            isBroken = source?.isBrokenSource == true,
                            actionLabel = stringResource(R.string.link_manager_change),
                            onAction = { pickerMode = LinkManagerPickerMode.SOURCE },
                            cardTestTag = "link_manager_find_source_card",
                            actionTestTag = "link_manager_find_change_source",
                        )
                    }

                    if (source == null) {
                        item(key = "find_empty_no_source") {
                            EmptyStateNote(text = stringResource(R.string.link_manager_empty_find_no_source))
                        }
                    } else if (linkMatches.isEmpty()) {
                        item(key = "find_empty") {
                            EmptyStateNote(text = stringResource(R.string.link_manager_empty_find))
                        }
                    } else {
                        items(items = linkMatches, key = { it.linkItem.id }) { match ->
                            val isSelected = match.linkItem.id in selectedFindLinkIds
                            FindLinkRow(
                                match = match,
                                selected = isSelected,
                                enabled = !isRunning,
                                onToggleSelect = {
                                    if (match.isMutableInBulk) {
                                        selectedFindLinkIds = if (isSelected) {
                                            selectedFindLinkIds - match.linkItem.id
                                        } else {
                                            selectedFindLinkIds + match.linkItem.id
                                        }
                                    }
                                },
                                onJump = { onJumpToLink(match.linkItem) },
                            )
                        }
                    }
                    item(key = "find_bottom_spacer") { Spacer(modifier = Modifier.height(8.dp)) }
                }

                // Sticky Footer for Find Links multi-select deletion
                if (selectedFindLinks.isNotEmpty()) {
                    StickySheetFooter {
                        ThemedButton(
                            onClick = { pendingDeleteConfirmIds = selectedFindLinks.map { it.id } },
                            enabled = !isRunning,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.error,
                                contentColor = cs.onError,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("link_manager_find_delete_cta"),
                        ) {
                            Text(
                                text = stringResource(R.string.link_manager_delete_selected_cta, selectedFindLinks.size),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            LinkManagerTab.REPLACE -> {
                LinkManagerReplaceTab(
                    inv = inv,
                    source = source,
                    replacementItem = replacementItem,
                    deleteLinksOnly = deleteLinksOnly,
                    linkMatches = linkMatches,
                    selectedReplaceLinkIds = selectedReplaceLinkIds,
                    isRunning = isRunning,
                    onPickSource = { pickerMode = LinkManagerPickerMode.SOURCE },
                    onPickReplacement = { pickerMode = LinkManagerPickerMode.REPLACEMENT },
                    onDeleteLinksOnlyChange = { deleteLinksOnly = it },
                    onToggleLinkSelection = { linkId, checked ->
                        selectedReplaceLinkIds = if (checked) {
                            selectedReplaceLinkIds - linkId
                        } else {
                            selectedReplaceLinkIds + linkId
                        }
                    },
                    onRequestDelete = { links -> pendingDeleteConfirmIds = links.map { it.id } },
                    onLaunchReplace = { links, target -> launchReplace(links, target) },
                )
            }

            LinkManagerTab.BROKEN_LINKS -> {
                LinkManagerBrokenLinksTab(
                    brokenLinks = brokenLinks,
                    brokenScope = brokenScope,
                    selectedBrokenLinkIds = selectedBrokenLinkIds,
                    isCrawlComplete = isCrawlComplete,
                    isRunning = isRunning,
                    onBrokenScopeChange = { brokenScope = it },
                    onToggleBrokenSelection = { linkId, checked ->
                        selectedBrokenLinkIds = if (checked) {
                            selectedBrokenLinkIds - linkId
                        } else {
                            selectedBrokenLinkIds + linkId
                        }
                    },
                    onReplaceSource = { linkItem ->
                        source = linkManagerSourceForItem(inv, linkItem)
                        deleteLinksOnly = false
                        activeTab = LinkManagerTab.REPLACE
                    },
                    onRequestDelete = { links -> pendingDeleteConfirmIds = links.map { it.id } },
                )
            }
        }
    }

    // Explicit destructive confirmation dialog for Delete links only & Broken Links bulk delete
    pendingDeleteConfirmLinks?.let { pendingLinks ->
        ConfirmDestructiveDialog(
            title = stringResource(R.string.link_manager_confirm_delete_title),
            message = pluralStringResource(
                R.plurals.link_manager_confirm_delete_body,
                pendingLinks.size,
                pendingLinks.size,
            ),
            confirmLabel = stringResource(R.string.link_manager_confirm_delete_action),
            confirmTestTag = "link_manager_confirm_delete_ok",
            dismissTestTag = "link_manager_confirm_delete_cancel",
            onConfirm = {
                pendingDeleteConfirmIds = null
                launchDelete(pendingLinks)
            },
            onDismiss = { pendingDeleteConfirmIds = null },
        )
    }

    // Nested inventory item picker for Source or Replacement item
    pickerMode?.let { mode ->
        val allowFolderLinks = mode == LinkManagerPickerMode.SOURCE &&
            (activeTab != LinkManagerTab.REPLACE || deleteLinksOnly)
        LinkManagerItemPickerSheet(
            inv = inv,
            title = if (mode == LinkManagerPickerMode.SOURCE) {
                stringResource(R.string.link_manager_picker_source_title)
            } else {
                stringResource(R.string.link_manager_picker_replacement_title)
            },
            allowLinks = mode == LinkManagerPickerMode.SOURCE,
            allowFolderLinks = allowFolderLinks,
            excludeItemId = if (mode == LinkManagerPickerMode.REPLACEMENT) source?.targetId else null,
            scanDispatcher = scanDispatcher,
            onSelect = { item ->
                if (mode == LinkManagerPickerMode.SOURCE) {
                    source = linkManagerSourceForItem(inv, item)
                } else {
                    replacementItemId = item.id
                }
                pickerMode = null
            },
            onDismiss = { pickerMode = null },
        )
    }
}

@Composable
private fun ColumnScope.LinkManagerReplaceTab(
    inv: InventoryState,
    source: LinkManagerSource?,
    replacementItem: InventoryItem?,
    deleteLinksOnly: Boolean,
    linkMatches: List<LinkMatch>,
    selectedReplaceLinkIds: Set<UUID>,
    isRunning: Boolean,
    onPickSource: () -> Unit,
    onPickReplacement: () -> Unit,
    onDeleteLinksOnlyChange: (Boolean) -> Unit,
    onToggleLinkSelection: (UUID, Boolean) -> Unit,
    onRequestDelete: (List<InventoryItem>) -> Unit,
    onLaunchReplace: (List<InventoryItem>, InventoryItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val mutableMatches = remember(linkMatches) { linkMatches.filter { it.isMutableInBulk } }
    val protectedCount = linkMatches.size - mutableMatches.size
    val selectedReplaceLinks = remember(mutableMatches, selectedReplaceLinkIds) {
        mutableMatches.filter { it.linkItem.id in selectedReplaceLinkIds }.map { it.linkItem }
    }
    val isFolderReplaceBlocked = source?.isFolder == true ||
        (selectedReplaceLinks.isNotEmpty() && selectedReplaceLinks.all { it.assetType == InventoryActionLogic.ASSET_LINK_FOLDER })
    val validReplacement = replacementItem?.takeIf { !it.isLink && it.id != source?.targetId }
    val canExecute = !isRunning &&
        source != null &&
        selectedReplaceLinks.isNotEmpty() &&
        (deleteLinksOnly || (!isFolderReplaceBlocked && validReplacement != null))

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .heightIn(max = 420.dp)
            .padding(horizontal = 16.dp)
            .testTag("link_manager_replace_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Source item card
        item(key = "replace_source_card") {
            LinkManagerItemCard(
                label = stringResource(R.string.link_manager_source_item),
                title = source?.displayName ?: stringResource(R.string.link_manager_choose_source),
                subtitle = source?.let { src ->
                    if (src.isBrokenSource) {
                        pluralStringResource(R.plurals.link_manager_source_broken_summary, mutableMatches.size, mutableMatches.size)
                    } else {
                        pluralStringResource(R.plurals.link_manager_source_summary, mutableMatches.size, src.folderBreadcrumb, mutableMatches.size)
                    }
                } ?: stringResource(R.string.link_manager_empty_find_no_source),
                isFolder = source?.isFolder == true,
                isBroken = source?.isBrokenSource == true,
                actionLabel = stringResource(R.string.link_manager_change),
                onAction = { if (!isRunning) onPickSource() },
                cardTestTag = "link_manager_source_card",
                actionTestTag = "link_manager_change_source",
            )
        }

        // Replacement item card (dimmed when Delete links only is active or folder replacement is blocked)
        item(key = "replace_target_card") {
            val replacementBreadcrumb = replacementItem?.let {
                InventoryLinkScanner.folderBreadcrumb(inv, it.parentId)
            }
            val replacementDisabled = deleteLinksOnly || isFolderReplaceBlocked
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (replacementDisabled) 0.42f else 1f),
            ) {
                LinkManagerItemCard(
                    label = stringResource(R.string.link_manager_replacement_item),
                    title = replacementItem?.name ?: stringResource(R.string.link_manager_choose_replacement),
                    subtitle = replacementBreadcrumb
                        ?: stringResource(R.string.link_manager_choose_replacement_subtitle),
                    isFolder = false,
                    isBroken = false,
                    accentIcon = replacementItem != null,
                    actionLabel = stringResource(R.string.link_manager_change),
                    actionEnabled = !replacementDisabled && !isRunning,
                    onAction = { if (!replacementDisabled && !isRunning) onPickReplacement() },
                    cardTestTag = "link_manager_replacement_card",
                    actionTestTag = "link_manager_change_replacement",
                )
            }
        }

        if (isFolderReplaceBlocked) {
            item(key = "replace_folder_links_note") {
                ThemedSurface(
                    role = ThemedSurfaceRole.CARD,
                    containerColor = cs.surfaceContainerHigh,
                    border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .testTag("link_manager_folder_replace_note"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.link_manager_folder_links_replace_blocked_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Delete links only switch (FIRE-17695)
        item(key = "replace_delete_only_toggle") {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .audioToggleable(
                            value = deleteLinksOnly,
                            enabled = !isRunning,
                            role = Role.Switch,
                            onValueChange = { onDeleteLinksOnlyChange(it) },
                        )
                        .padding(vertical = 10.dp)
                        .testTag("link_manager_delete_only_row"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.link_manager_delete_links_only),
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.link_manager_delete_links_only_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    ThemedSwitch(
                        checked = deleteLinksOnly,
                        onCheckedChange = null,
                        enabled = !isRunning,
                        modifier = Modifier.testTag("link_manager_delete_only_switch"),
                    )
                }
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            }
        }

        // Affected outfits & folders checkable preview list
        item(key = "replace_affected_header") {
            Text(
                text = stringResource(R.string.link_manager_affected_folders, mutableMatches.size),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.linkpointHeading(),
            )
        }

        if (mutableMatches.isEmpty()) {
            item(key = "replace_empty") {
                EmptyStateNote(text = stringResource(R.string.link_manager_empty_replace))
            }
        } else {
            item(key = "replace_affected_list") {
                ThemedSurface(
                    role = ThemedSurfaceRole.CARD,
                    containerColor = cs.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        mutableMatches.forEachIndexed { index, match ->
                            val checked = match.linkItem.id in selectedReplaceLinkIds
                            ReplaceAffectedRow(
                                match = match,
                                checked = checked,
                                enabled = !isRunning,
                                onToggle = { onToggleLinkSelection(match.linkItem.id, checked) },
                            )
                            if (index < mutableMatches.lastIndex) {
                                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                            }
                        }
                    }
                }
            }
        }

        // Subtle COF skipped info note
        item(key = "replace_cof_note") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (protectedCount > 0) {
                        pluralStringResource(R.plurals.link_manager_cof_skipped_note_with_count, protectedCount, protectedCount)
                    } else {
                        stringResource(R.string.link_manager_cof_skipped_note)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }

        item(key = "replace_bottom_spacer") { Spacer(modifier = Modifier.height(6.dp)) }
    }

    // Sticky Primary Action Footer
    StickySheetFooter {
        val count = selectedReplaceLinks.size
        val buttonColors = if (deleteLinksOnly) {
            ButtonDefaults.buttonColors(
                containerColor = cs.error,
                contentColor = cs.onError,
            )
        } else {
            ButtonDefaults.buttonColors(
                containerColor = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
            )
        }
        val label = if (deleteLinksOnly) {
            pluralStringResource(R.plurals.link_manager_delete_cta, count, count)
        } else {
            pluralStringResource(R.plurals.link_manager_replace_cta, count, count)
        }
        ThemedButton(
            onClick = {
                if (deleteLinksOnly) {
                    onRequestDelete(selectedReplaceLinks)
                } else if (!isFolderReplaceBlocked && validReplacement != null) {
                    onLaunchReplace(selectedReplaceLinks, validReplacement)
                }
            },
            enabled = canExecute,
            colors = buttonColors,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("link_manager_primary_cta"),
        ) {
            Text(text = label, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ColumnScope.LinkManagerBrokenLinksTab(
    brokenLinks: List<BrokenLinkEntry>,
    brokenScope: BrokenLinkScope,
    selectedBrokenLinkIds: Set<UUID>,
    isCrawlComplete: Boolean,
    isRunning: Boolean,
    onBrokenScopeChange: (BrokenLinkScope) -> Unit,
    onToggleBrokenSelection: (UUID, Boolean) -> Unit,
    onReplaceSource: (InventoryItem) -> Unit,
    onRequestDelete: (List<InventoryItem>) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val groupedBroken = remember(brokenLinks) {
        brokenLinks.groupBy { it.folderBreadcrumb }
    }
    val selectedBrokenLinks = remember(brokenLinks, selectedBrokenLinkIds) {
        brokenLinks.filter { it.isDeletableInBulk && it.linkItem.id in selectedBrokenLinkIds }
            .map { it.linkItem }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f, fill = false),
    ) {
        // Scope filter chips: My Outfits vs All Inventory
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 10.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedChip(
                selected = brokenScope == BrokenLinkScope.MY_OUTFITS,
                onClick = { onBrokenScopeChange(BrokenLinkScope.MY_OUTFITS) },
                label = { Text(stringResource(R.string.link_manager_scope_my_outfits)) },
                modifier = Modifier.testTag("link_manager_scope_my_outfits"),
            )
            ThemedChip(
                selected = brokenScope == BrokenLinkScope.ALL_INVENTORY,
                onClick = { onBrokenScopeChange(BrokenLinkScope.ALL_INVENTORY) },
                label = { Text(stringResource(R.string.link_manager_scope_all_inventory)) },
                modifier = Modifier.testTag("link_manager_scope_all_inventory"),
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (brokenLinks.isEmpty()) {
                item(key = "broken_empty") {
                    EmptyStateNote(
                        text = if (!isCrawlComplete) {
                            stringResource(R.string.link_manager_empty_broken_partial)
                        } else {
                            stringResource(R.string.link_manager_empty_broken)
                        },
                    )
                }
            } else {
                groupedBroken.forEach { (breadcrumb, entries) ->
                    item(key = "broken_group_$breadcrumb") {
                        Text(
                            text = breadcrumb,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = 4.dp, bottom = 2.dp)
                                .linkpointHeading(),
                        )
                    }
                    items(items = entries, key = { it.linkItem.id }) { entry ->
                        val checked = entry.linkItem.id in selectedBrokenLinkIds
                        BrokenLinkRow(
                            entry = entry,
                            selected = checked,
                            enabled = !isRunning,
                            onToggleSelect = {
                                if (entry.isDeletableInBulk) {
                                    onToggleBrokenSelection(entry.linkItem.id, checked)
                                }
                            },
                            onReplaceSource = { onReplaceSource(entry.linkItem) },
                        )
                    }
                }
            }
            item(key = "broken_bottom_spacer") { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    StickySheetFooter {
        ThemedButton(
            onClick = { onRequestDelete(selectedBrokenLinks) },
            enabled = !isRunning && selectedBrokenLinks.isNotEmpty(),
            colors = ButtonDefaults.buttonColors(
                containerColor = cs.error,
                contentColor = cs.onError,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("link_manager_broken_delete_cta"),
        ) {
            Text(
                text = stringResource(R.string.link_manager_delete_selected_cta, selectedBrokenLinks.size),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LinkManagerSegmentedTabs(
    activeTab: LinkManagerTab,
    findCount: Int?,
    brokenCount: Int,
    onSelectTab: (LinkManagerTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.TILE,
        shape = LocalLinkpointLook.current.chipShape,
        containerColor = cs.surfaceContainerLow,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(2.dp)
                .selectableGroup(),
        ) {
            val findLabel = if (findCount != null) {
                stringResource(R.string.link_manager_tab_find_count, findCount)
            } else {
                stringResource(R.string.link_manager_tab_find)
            }
            val replaceLabel = stringResource(R.string.link_manager_tab_replace)
            val brokenLabel = if (brokenCount > 0) {
                stringResource(R.string.link_manager_tab_broken_count, brokenCount)
            } else {
                stringResource(R.string.link_manager_tab_broken)
            }

            SegmentedTabButton(
                label = findLabel,
                selected = activeTab == LinkManagerTab.FIND_LINKS,
                onClick = { onSelectTab(LinkManagerTab.FIND_LINKS) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("link_manager_tab_find"),
            )
            SegmentedTabButton(
                label = replaceLabel,
                selected = activeTab == LinkManagerTab.REPLACE,
                onClick = { onSelectTab(LinkManagerTab.REPLACE) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("link_manager_tab_replace"),
            )
            SegmentedTabButton(
                label = brokenLabel,
                selected = activeTab == LinkManagerTab.BROKEN_LINKS,
                onClick = { onSelectTab(LinkManagerTab.BROKEN_LINKS) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("link_manager_tab_broken"),
            )
        }
    }
}

@Composable
private fun SegmentedTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = if (selected) cs.primaryContainer else cs.surfaceContainerLow
    val contentColor = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(LocalLinkpointLook.current.chipShape)
            .background(containerColor)
            .semantics { this.selected = selected }
            .audioClickable(
                role = Role.Tab,
                sound = if (selected) null else UiInteractionSound.TAB_SWITCH,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UnloadedFoldersBanner(
    unloadedCount: Int,
    crawlProgress: InventoryCrawlProgress,
    onScanRemaining: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = cs.surfaceContainerHigh,
        modifier = modifier.testTag("link_manager_unloaded_banner"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = cs.tertiary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (crawlProgress.isCrawling) {
                        stringResource(
                            R.string.link_manager_unloaded_crawling,
                            crawlProgress.loadedFolders,
                            crawlProgress.totalFolders,
                        )
                    } else {
                        pluralStringResource(R.plurals.link_manager_unloaded_warning, unloadedCount, unloadedCount)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            if (crawlProgress.isCrawling) {
                val fraction = if (crawlProgress.totalFolders > 0) {
                    (crawlProgress.loadedFolders.toFloat() / crawlProgress.totalFolders.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                ThemedLinearTrack(
                    progress = fraction,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                ThemedButton(
                    onClick = onScanRemaining,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("link_manager_scan_remaining"),
                ) {
                    Text(stringResource(R.string.link_manager_scan_remaining_folders))
                }
            }
        }
    }
}

@Composable
private fun LinkManagerProgressBanner(
    progress: LinkBulkProgress,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = cs.surfaceContainerHigh,
        border = BorderStroke(LocalLinkpointLook.current.controlBorderWidth, cs.primary.copy(alpha = 0.5f)),
        modifier = modifier
            .linkpointPoliteStatus()
            .testTag("link_manager_progress_banner"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.link_manager_progress_running,
                        progress.totalFolders,
                        progress.completedFolders,
                        progress.totalFolders,
                        progress.succeededCount,
                        progress.skippedCount,
                        progress.failedCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                ThemedButton(
                    onClick = onCancel,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("link_manager_cancel_job"),
                ) {
                    Text(stringResource(R.string.link_manager_cancel))
                }
            }
            val fraction = if (progress.totalFolders > 0) {
                (progress.completedFolders.toFloat() / progress.totalFolders.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            ThemedLinearTrack(
                progress = fraction,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LinkManagerResultBanner(
    result: LinkBulkOperationResult,
    modifier: Modifier = Modifier,
    onRetryFailed: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val isError = result.failedCount > 0 || result.cancelled
    var detailsExpanded by rememberSaveable(
        result.succeededCount,
        result.skippedCount,
        result.failedCount,
        result.cancelled,
        result.errors.size,
    ) { mutableStateOf(false) }

    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = if (isError) cs.subtleContainerTint(ContainerTone.ERROR) else cs.primaryContainer.copy(alpha = 0.2f),
        border = BorderStroke(
            LocalLinkpointLook.current.controlBorderWidth,
            if (isError) cs.error.copy(alpha = 0.6f) else cs.primary.copy(alpha = 0.4f),
        ),
        modifier = modifier.testTag("link_manager_result_banner"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (result.cancelled) {
                    pluralStringResource(
                        R.plurals.link_manager_status_cancelled,
                        result.succeededCount,
                        result.succeededCount,
                        result.skippedCount,
                        result.failedCount,
                    )
                } else {
                    pluralStringResource(
                        R.plurals.link_manager_status_done,
                        result.succeededCount,
                        result.succeededCount,
                        result.skippedCount,
                        result.failedCount,
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurface,
                modifier = Modifier
                    .then(
                        if (isError) {
                            Modifier.linkpointAssertiveAlert()
                        } else {
                            Modifier.linkpointPoliteStatus()
                        },
                    )
                    .testTag("link_manager_result_summary"),
            )

            if (result.errors.isNotEmpty() || onRetryFailed != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (result.errors.isNotEmpty()) {
                        ThemedButton(
                            onClick = { detailsExpanded = !detailsExpanded },
                            variant = ThemedButtonVariant.TEXT,
                            stateDescription = stringResource(
                                if (detailsExpanded) R.string.a11y_state_expanded else R.string.a11y_state_collapsed,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .linkpointExpandableState(
                                    expanded = detailsExpanded,
                                    expandedStateLabel = stringResource(R.string.a11y_state_expanded),
                                    collapsedStateLabel = stringResource(R.string.a11y_state_collapsed),
                                )
                                .testTag("link_manager_result_details_toggle"),
                        ) {
                            Text(
                                text = if (detailsExpanded) {
                                    stringResource(R.string.link_manager_hide_error_details)
                                } else {
                                    pluralStringResource(
                                        R.plurals.link_manager_show_error_details,
                                        result.errors.size,
                                        result.errors.size,
                                    )
                                },
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Icon(
                                imageVector = if (detailsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (onRetryFailed != null) {
                        ThemedButton(
                            onClick = onRetryFailed,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("link_manager_retry_failed"),
                        ) {
                            Text(text = stringResource(R.string.link_manager_retry_failed))
                        }
                    }
                }
            }

            if (detailsExpanded && result.errors.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .testTag("link_manager_result_errors_list"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    result.errors.forEachIndexed { index, error ->
                        val localized = error.formatLocalized()
                        val detail = error.detail?.trim()?.takeIf { it.isNotEmpty() && it != localized }
                        val line = if (detail != null) "$localized ($detail)" else localized
                        Text(
                            text = "• $line",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.error,
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {}
                                .testTag("link_manager_result_error_$index"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkManagerItemCard(
    label: String,
    title: String,
    subtitle: String,
    isFolder: Boolean,
    isBroken: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    cardTestTag: String,
    actionTestTag: String,
    accentIcon: Boolean = false,
    actionEnabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
            ThemedButton(
                onClick = onAction,
                enabled = actionEnabled,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(actionTestTag),
            ) {
                Text(actionLabel)
            }
        }
        ThemedSurface(
            role = ThemedSurfaceRole.CARD,
            containerColor = cs.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(cardTestTag),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(
                            when {
                                isBroken -> cs.subtleContainerTint(ContainerTone.ERROR)
                                accentIcon -> cs.primaryContainer.copy(alpha = 0.2f)
                                else -> cs.surfaceContainerHighest
                            },
                        ),
                ) {
                    Icon(
                        imageVector = when {
                            isBroken -> Icons.Filled.LinkOff
                            isFolder -> Icons.Filled.Folder
                            else -> Icons.Filled.Checkroom
                        },
                        contentDescription = null,
                        tint = when {
                            isBroken -> cs.error
                            accentIcon -> cs.primary
                            else -> cs.onSurfaceVariant
                        },
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun FindLinkRow(
    match: LinkMatch,
    selected: Boolean,
    enabled: Boolean,
    onToggleSelect: () -> Unit,
    onJump: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = cs.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("link_manager_find_row_${match.linkItem.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val selectLabel = stringResource(R.string.settings_parcel_bounds_select_mode)
            val checkboxContentDescription = AccessibleControlsDefaults.formatEntityActionLabel(
                action = selectLabel,
                entity = match.linkItem.name,
                fallbackEntity = match.folderBreadcrumb,
            )
            ThemedCheckbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() },
                enabled = enabled && match.isMutableInBulk,
                modifier = Modifier
                    .semantics { contentDescription = checkboxContentDescription }
                    .testTag("link_manager_find_cb_${match.linkItem.id}"),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = match.linkItem.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        match.isInCurrentOutfit -> "${match.folderBreadcrumb} · ${stringResource(R.string.link_manager_protected_cof)}"
                        match.isInLibrary -> "${match.folderBreadcrumb} · ${stringResource(R.string.link_manager_protected_library)}"
                        else -> match.folderBreadcrumb
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedButton(
                onClick = onJump,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("link_manager_jump_${match.linkItem.id}"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(4.dp))
                Text(stringResource(R.string.link_manager_jump))
            }
        }
    }
}

@Composable
internal fun ReplaceAffectedRow(
    match: LinkMatch,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .audioToggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("link_manager_replace_row_${match.linkItem.id}"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedCheckbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.testTag("link_manager_replace_cb_${match.linkItem.id}"),
        )
        Column(modifier = Modifier.weight(1f).themedEnabledState(enabled)) {
            Text(
                text = match.parentFolderName,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (match.preservesWearableLayerOrder) {
                    stringResource(R.string.link_manager_preserves_layer_order, match.folderBreadcrumb)
                } else {
                    match.folderBreadcrumb
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BrokenLinkRow(
    entry: BrokenLinkEntry,
    selected: Boolean,
    enabled: Boolean,
    onToggleSelect: () -> Unit,
    onReplaceSource: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val reasonLabel = when (entry.reason) {
        BrokenLinkReason.NULL_OR_ZERO_TARGET -> stringResource(R.string.link_manager_broken_reason_null)
        BrokenLinkReason.SELF_OR_CYCLE -> stringResource(R.string.link_manager_broken_reason_cycle)
        BrokenLinkReason.TARGET_MISSING -> stringResource(R.string.link_manager_broken_reason_missing)
    }
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = cs.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("link_manager_broken_row_${entry.linkItem.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val selectLabel = stringResource(R.string.settings_parcel_bounds_select_mode)
            val checkboxContentDescription = AccessibleControlsDefaults.formatEntityActionLabel(
                action = selectLabel,
                entity = entry.linkItem.name,
                fallbackEntity = entry.folderBreadcrumb,
            )
            ThemedCheckbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() },
                enabled = enabled && entry.isDeletableInBulk,
                modifier = Modifier
                    .semantics { contentDescription = checkboxContentDescription }
                    .testTag("link_manager_broken_cb_${entry.linkItem.id}"),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.linkItem.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (entry.isInCurrentOutfit) {
                        "$reasonLabel · ${stringResource(R.string.link_manager_protected_cof)}"
                    } else {
                        reasonLabel
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!entry.isFolderLink) {
                ThemedButton(
                    onClick = onReplaceSource,
                    enabled = enabled,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("link_manager_replace_source_${entry.linkItem.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SwapHoriz,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(stringResource(R.string.link_manager_replace_source))
                }
            }
        }
    }
}

@Composable
private fun StickySheetFooter(
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun EmptyStateNote(text: String) {
    val cs = MaterialTheme.colorScheme
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        containerColor = cs.surfaceContainerLow,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkManagerItemPickerSheet(
    inv: InventoryState,
    title: String,
    allowLinks: Boolean,
    allowFolderLinks: Boolean = allowLinks,
    excludeItemId: UUID?,
    scanDispatcher: CoroutineDispatcher,
    onSelect: (InventoryItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    var scanResult by remember { mutableStateOf(PickerScanResult()) }

    LaunchedEffect(inv, query, allowLinks, allowFolderLinks, excludeItemId) {
        val q = query.trim().lowercase()
        scanResult = withContext(scanDispatcher) {
            val matched = ArrayList<InventoryItem>()
            for ((_, items) in inv.items) {
                for (item in items) {
                    if (!allowLinks && item.isLink) continue
                    if (!allowFolderLinks && item.assetType == InventoryActionLogic.ASSET_LINK_FOLDER) continue
                    if (excludeItemId != null && item.id == excludeItemId) continue
                    if (inv.isItemInTrash(item) || inv.isItemInCurrentOutfit(item)) continue
                    if (q.isNotEmpty() && !item.name.lowercase().contains(q)) continue
                    matched += item
                }
            }
            val nameComparator = LocaleFormatters.stringComparator()
            matched.sortWith(
                compareBy(nameComparator) { item: InventoryItem -> item.name }
                    .thenBy { it.id.toString() },
            )
            val totalMatches = matched.size
            val breadcrumbCache = HashMap<UUID, String>()
            val topItems = matched.take(PICKER_MAX_RESULTS).map { item ->
                val crumb = breadcrumbCache.getOrPut(item.parentId) {
                    InventoryLinkScanner.folderBreadcrumb(inv, item.parentId)
                }
                item to crumb
            }
            PickerScanResult(items = topItems, totalMatchCount = totalMatches)
        }
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = title,
        modifier = Modifier.testTag("link_manager_item_picker_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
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
                    modifier = Modifier
                        .weight(1f)
                        .linkpointHeading(),
                )
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("link_manager_picker_close"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.link_manager_close_cd),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }

            ThemedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.link_manager_picker_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("link_manager_picker_search"),
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (scanResult.items.isEmpty()) {
                    item(key = "picker_empty") {
                        EmptyStateNote(text = stringResource(R.string.link_manager_picker_empty))
                    }
                } else {
                    if (scanResult.totalMatchCount > PICKER_MAX_RESULTS) {
                        item(key = "picker_cap_notice") {
                            ThemedSurface(
                                role = ThemedSurfaceRole.CARD,
                                containerColor = cs.surfaceContainerHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {}
                                    .linkpointPoliteStatus()
                                    .testTag("link_manager_picker_cap_notice"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Info,
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = pluralStringResource(
                                            R.plurals.link_manager_picker_cap_notice,
                                            scanResult.totalMatchCount,
                                            scanResult.items.size,
                                            scanResult.totalMatchCount,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurface,
                                    )
                                }
                            }
                        }
                    }
                    items(items = scanResult.items, key = { it.first.id }) { (item, breadcrumb) ->
                        ThemedSurface(
                            role = ThemedSurfaceRole.CARD,
                            containerColor = cs.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .audioClickable(role = Role.Button) { onSelect(item) }
                                .testTag("link_manager_picker_item_${item.id}"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Inventory2,
                                    contentDescription = null,
                                    tint = cs.primary,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = breadcrumb,
                                        style = MaterialTheme.typography.bodySmall,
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
