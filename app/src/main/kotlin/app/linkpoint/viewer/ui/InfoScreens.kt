package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.LabelOff
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.BulkInventoryResult
import app.linkpoint.core.model.GroupBanListState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupMembersState
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.GroupTitle
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.core.tools.Ics
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import app.linkpoint.core.tools.NotecardParser as ToolsNotecardParser

private val groupNoticeTimeFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

private val UuidListSaver = listSaver<List<UUID>, String>(
    save = { list -> list.map(UUID::toString) },
    restore = { saved -> saved.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() } },
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(host: ViewerHost) {
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val uiScope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    var path by rememberSaveable(stateSaver = UuidListSaver) { mutableStateOf<List<UUID>>(emptyList()) }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_INVENTORY] ?: "all"
    val activeTab = when (activeSubView) {
        "recent" -> InventoryTab.RECENT
        "worn" -> InventoryTab.WORN
        "inbox" -> InventoryTab.INBOX
        else -> InventoryTab.ALL
    }
    var baseFilterState by remember { mutableStateOf(InventoryFilterState()) }
    val filterState = remember(baseFilterState, activeTab) { baseFilterState.copy(tab = activeTab) }
    var recentWindow by remember { mutableStateOf(RecentTimeWindow.LAST_7D) }
    var sortOrder by remember { mutableStateOf(InventorySortOrder.NAME_ASC) }
    var selectedAssetTypes by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var inventoryLoadAttempt by remember { mutableIntStateOf(0) }
    var forceRefreshNonce by remember { mutableIntStateOf(0) }
    var lastHandledRefreshNonce by remember { mutableIntStateOf(0) }
    var canRetryInventoryLoad by remember { mutableStateOf(false) }
    var mutationBusy by remember { mutableStateOf(false) }

    // Organization & item action dialogs / sheets
    var activeSheetTarget by remember { mutableStateOf<InventoryTarget?>(null) }
    var sharingTarget by remember { mutableStateOf<InventoryTarget?>(null) }
    var propertiesItem by remember { mutableStateOf<InventoryItem?>(null) }
    var propertiesFeedback by remember { mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle) }
    var createFolderParentId by remember { mutableStateOf<UUID?>(null) }
    var newFolderName by remember { mutableStateOf("") }
    var renamingTarget by remember { mutableStateOf<InventoryTarget?>(null) }
    var renameText by remember { mutableStateOf("") }
    var movingTarget by remember { mutableStateOf<InventoryTarget?>(null) }
    var copyingTarget by remember { mutableStateOf<InventoryItem?>(null) }
    var linkingTarget by remember { mutableStateOf<InventoryItem?>(null) }
    var confirmPermanentDelete by remember { mutableStateOf<InventoryTarget?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    // Primary tap modals: Landmark teleport confirmation & Notecard UTF-8 reader
    var confirmLandmarkTeleport by remember { mutableStateOf<InventoryItem?>(null) }
    var readingNotecard by remember { mutableStateOf<InventoryItem?>(null) }
    var notecardBody by remember { mutableStateOf<String?>(null) }
    var notecardLoading by remember { mutableStateOf(false) }
    var notecardError by remember { mutableStateOf<String?>(null) }
    var notecardReloadNonce by remember { mutableIntStateOf(0) }
    var editingNotecardItem by remember { mutableStateOf<InventoryItem?>(null) }
    var editingNotecardLoading by remember { mutableStateOf(false) }
    var editingNotecardError by remember { mutableStateOf<String?>(null) }
    var editingNotecardReloadNonce by remember { mutableIntStateOf(0) }
    var previewingTexture by remember { mutableStateOf<InventoryItem?>(null) }
    var editingScript by remember { mutableStateOf<InventoryItem?>(null) }
    var notecardEditorMode by remember { mutableStateOf<NotecardEditMode?>(null) }
    var addToAoItem by remember { mutableStateOf<InventoryItem?>(null) }
    var attachPickerItem by remember { mutableStateOf<InventoryItem?>(null) }
    var outfitNotice by remember { mutableStateOf<String?>(null) }
    var showAssetUpload by remember { mutableStateOf(false) }
    // Multi-select & bulk action state
    var selectionState by remember { mutableStateOf(InventorySelectionState()) }
    var bulkProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var bulkActionVerb by remember { mutableStateOf<String?>(null) }
    var confirmBulkDelete by remember { mutableStateOf(false) }
    var showBulkMovePicker by remember { mutableStateOf(false) }
    var showBulkSharePicker by remember { mutableStateOf(false) }
    var confirmBulkPermanentDelete by remember { mutableStateOf(false) }
    var bulkFailureDetails by remember { mutableStateOf<List<String>>(emptyList()) }
    val root = inv.rootId
    val hasActiveSearch = filterQuery.isNotBlank() || selectedAssetTypes.isNotEmpty() || filterState.hasActiveItemFilter || filterState.includeTrash
    fun clearActiveSelection() {
        if (selectionState.hasSelection) {
            selectionState = selectionState.clearSelection()
        }
    }
    LaunchedEffect(activeTab) {
        clearActiveSelection()
        when (activeTab) {
            InventoryTab.RECENT -> sortOrder = InventorySortOrder.NEWEST_FIRST
            InventoryTab.ALL -> sortOrder = InventorySortOrder.NAME_ASC
            else -> Unit
        }
    }
    fun clearSearchAndFilters() {
        clearActiveSelection()
        filterQuery = ""
        selectedAssetTypes = emptySet()
        baseFilterState = baseFilterState.copy(
            assetFilter = InventoryAssetFilter.ALL,
            permissionFilters = emptySet(),
            includeTrash = false,
        )
    }
    val inventoryBackEnabled = !showAssetUpload && (mutationBusy || selectionState.isMultiSelectMode || filterState.tab != InventoryTab.ALL || hasActiveSearch || path.isNotEmpty())
    val handleInventoryBack: () -> Unit = {
        if (!mutationBusy) {
            when {
                selectionState.isMultiSelectMode -> selectionState = selectionState.exitMultiSelect()

                hasActiveSearch -> clearSearchAndFilters()

                filterState.tab != InventoryTab.ALL -> {
                    clearActiveSelection()
                    host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                    sortOrder = InventorySortOrder.NAME_ASC
                }

                else -> {
                    clearActiveSelection()
                    path = path.dropLast(1)
                }
            }
        }
    }
    // RLVa @showinv=n locks the whole inventory screen; emergency release stays reachable.
    val inventoryLocked = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canOpenInventory()
    }
    if (inventoryLocked) {
        RlvaLockedScreenPlaceholder(
            title = stringResource(R.string.more_inventory_label),
            message = "Inventory is locked by an active RLVa restriction (@showinv).",
            onEmergencyClear = { host.session.clearRlvaRestrictions() },
            onDisableRlva = { host.setRlvaEnabled(false) },
            modifier = Modifier.testTag("inventory_rlva_locked"),
        )
        return
    }
    if (root == null) {
        LinkpointStateBlock(
            message = "The grid sent no inventory.",
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    if (showAssetUpload) {
        val currentFolderId = path.lastOrNull() ?: root
        AssetUploadScreen(
            host = host,
            initialFolderId = currentFolderId,
            onClose = { showAssetUpload = false },
        )
        return
    }

    // Keep current navigation path valid with full parent ancestry if a folder was moved or deleted.
    LaunchedEffect(inv.folders, path) {
        val reconciled = InventoryActionLogic.reconcileNavigationPath(inv, path)
        if (reconciled != path) {
            path = reconciled
        }
    }

    // Clear active selections whenever the visible view context changes so hidden off-screen entries are never mutated.
    LaunchedEffect(filterState, path, filterQuery, selectedAssetTypes, recentWindow) {
        clearActiveSelection()
    }

    // Prune deleted or missing IDs from multi-select state whenever inventory updates.
    LaunchedEffect(inv, selectionState.selectedIds) {
        if (selectionState.selectedIds.isNotEmpty()) {
            val validIds = buildSet {
                addAll(inv.folders.keys)
                inv.items.values.forEach { list -> list.forEach { add(it.id) } }
            }
            val pruned = selectionState.retainValid(validIds)
            if (pruned != selectionState) {
                selectionState = pruned
            }
        }
    }

    val selectedTargets = remember(inv, selectionState.selectedIds) {
        InventoryActionLogic.resolveSelectedTargets(inv, selectionState.selectedIds)
    }
    val bulkCaps = remember(inv, selectedTargets, wornWearables, wornAttachmentIds) {
        InventoryActionLogic.bulkCapabilitiesFor(
            state = inv,
            targets = selectedTargets,
            wornWearables = wornWearables,
            wornAttachmentIds = wornAttachmentIds,
        )
    }
    val bulkVerbMoving = stringResource(R.string.inventory_bulk_verb_moving)
    val bulkVerbDeleting = stringResource(R.string.inventory_bulk_verb_deleting)
    val bulkVerbRestoring = stringResource(R.string.inventory_bulk_verb_restoring)
    val bulkVerbPurging = stringResource(R.string.inventory_bulk_verb_purging)
    val bulkVerbWearing = stringResource(R.string.inventory_bulk_verb_wearing)
    val bulkVerbDetaching = stringResource(R.string.inventory_bulk_verb_detaching)
    val bulkVerbSharing = stringResource(R.string.inventory_bulk_verb_sharing)
    val bulkPastMoved = stringResource(R.string.inventory_bulk_past_moved)
    val bulkPastTrashed = stringResource(R.string.inventory_bulk_past_trashed)
    val bulkPastRestored = stringResource(R.string.inventory_bulk_past_restored)
    val bulkPastDeleted = stringResource(R.string.inventory_bulk_past_deleted)
    val bulkPastWorn = stringResource(R.string.inventory_bulk_past_worn)
    val bulkPastDetached = stringResource(R.string.inventory_bulk_past_detached)
    val bulkPastShared = stringResource(R.string.inventory_bulk_past_shared)

    fun runBulkOperation(
        verb: String,
        pastTense: String,
        block: suspend (onProgress: (Int, Int) -> Unit) -> BulkInventoryResult,
    ) {
        uiScope.launch {
            mutationBusy = true
            bulkActionVerb = verb
            bulkProgress = 0 to selectedTargets.size
            bulkFailureDetails = emptyList()
            error = null
            canRetryInventoryLoad = false
            try {
                val result = block { done, total ->
                    bulkProgress = done to total
                }
                selectionState = if (result.hasFailures) {
                    selectionState.copy(selectedIds = result.failedIds)
                } else {
                    selectionState.exitMultiSelect()
                }
                if (result.hasFailures) {
                    bulkFailureDetails = result.errors.filter { it.isNotBlank() }.distinct()
                }
                val summary = InventoryActionLogic.formatBulkActionSummary(
                    actionPastTense = pastTense,
                    succeeded = result.succeeded,
                    failed = result.failed,
                )
                snack.currentSnackbarData?.dismiss()
                snack.showSnackbar(
                    message = summary,
                    duration = SnackbarDuration.Short,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "Could not complete $verb"
                error = msg
                snack.currentSnackbarData?.dismiss()
                snack.showSnackbar(
                    message = msg,
                    duration = SnackbarDuration.Short,
                )
            } finally {
                bulkProgress = null
                bulkActionVerb = null
                mutationBusy = false
            }
        }
    }

    val current = path.lastOrNull() ?: root
    val currentFolder = inv.folders[current]
    val trashId = inv.trashFolderId()
    val isTrashRoot = currentFolder?.typeDefault == 14 || (trashId != null && current == trashId)
    val isInTrashSubtree = isTrashRoot || (trashId != null && inv.isInSubtree(current, trashId))
    val isInCurrentOutfitSubtree = inv.isCurrentOutfitFolder(current)
    val defaultLoadError = stringResource(R.string.inventory_load_failed)

    fun runMutation(actionLabel: String, block: suspend () -> Unit) {
        uiScope.launch {
            mutationBusy = true
            error = null
            canRetryInventoryLoad = false
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not $actionLabel"
            } finally {
                mutationBusy = false
            }
        }
    }

    // Fetch a folder's contents the first time it is opened, when invalidated, or whenever the user taps Refresh.
    LaunchedEffect(current, current in inv.loaded, inventoryLoadAttempt, forceRefreshNonce) {
        val isForcedRefresh = forceRefreshNonce != lastHandledRefreshNonce
        if (isForcedRefresh) {
            lastHandledRefreshNonce = forceRefreshNonce
        }
        if (!isForcedRefresh && current in inv.loaded) {
            error = null
            canRetryInventoryLoad = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        canRetryInventoryLoad = false
        try {
            host.session.fetchInventoryFolder(current, force = isForcedRefresh)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: defaultLoadError
            canRetryInventoryLoad = true
        } finally {
            loading = false
        }
    }

    // Fetch notecard asset text whenever a notecard is opened or retried.
    LaunchedEffect(readingNotecard?.id, notecardReloadNonce) {
        val card = readingNotecard ?: return@LaunchedEffect
        notecardLoading = true
        notecardError = null
        notecardBody = null
        try {
            notecardBody = host.session.fetchNotecardText(card)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notecardError = e.message ?: "Could not load notecard."
        } finally {
            notecardLoading = false
        }
    }

    // Fetch existing notecard text before opening the editor so failures never overwrite with blank text.
    LaunchedEffect(editingNotecardItem?.id, editingNotecardReloadNonce) {
        val card = editingNotecardItem ?: return@LaunchedEffect
        editingNotecardLoading = true
        editingNotecardError = null
        try {
            val existing = host.session.fetchNotecardText(card)
            editingNotecardItem = null
            notecardEditorMode = NotecardEditMode.Edit(card, existing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            editingNotecardError = e.message?.takeIf { it.isNotBlank() } ?: "Could not load notecard."
        } finally {
            editingNotecardLoading = false
        }
    }

    val nowEpochSec = remember(inv, filterState.tab, recentWindow, forceRefreshNonce) {
        System.currentTimeMillis() / 1000L
    }
    val minCreationDateSec = remember(filterState.tab, recentWindow, nowEpochSec, host.session.loginTimestampSec) {
        if (filterState.tab == InventoryTab.RECENT) {
            recentWindow.cutoffEpochSec(nowEpochSec, host.session.loginTimestampSec)
        } else {
            0
        }
    }
    val isBrowseMode = InventoryActionLogic.isBrowseMode(
        query = filterQuery,
        filter = filterState,
        selectedAssetTypes = selectedAssetTypes,
    )
    val currentFolderItems = inv.items[current]
    val browseFolders = remember(inv.folders, current, isBrowseMode) {
        if (isBrowseMode) InventoryActionLogic.directChildren(inv, current) else emptyList()
    }
    val browseItems = remember(currentFolderItems, sortOrder, isBrowseMode) {
        if (isBrowseMode) InventoryActionLogic.sortItemsByOrder(currentFolderItems.orEmpty(), sortOrder) else emptyList()
    }
    var asyncVisible by remember { mutableStateOf<InventoryVisibleEntries?>(null) }
    var lastAsyncQuery by remember { mutableStateOf(filterQuery) }
    LaunchedEffect(
        isBrowseMode,
        inv,
        current,
        filterQuery,
        filterState,
        wornWearables,
        wornAttachmentIds,
        selectedAssetTypes,
        minCreationDateSec,
        sortOrder,
    ) {
        if (isBrowseMode) {
            asyncVisible = null
            lastAsyncQuery = filterQuery
            return@LaunchedEffect
        }
        val queryChanged = filterQuery != lastAsyncQuery
        lastAsyncQuery = filterQuery
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = queryChanged,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = asyncVisible != null,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        asyncVisible = InventoryActionLogic.resolveVisibleEntriesOffMainThread(
            state = inv,
            currentFolderId = current,
            query = filterQuery,
            filter = filterState,
            wornWearables = wornWearables,
            wornAttachmentIds = wornAttachmentIds,
            selectedAssetTypes = selectedAssetTypes,
            minCreationDateSec = minCreationDateSec,
            sortOrder = sortOrder,
            dispatcher = Dispatchers.Default,
        )
    }
    val visible = if (isBrowseMode) {
        InventoryVisibleEntries(
            isGlobalSearch = false,
            folders = browseFolders,
            items = browseItems,
            isRecentView = false,
            unloadedFolderCount = if (crawlProgress.totalFolders > 0) {
                (crawlProgress.totalFolders - crawlProgress.loadedFolders).coerceAtLeast(0)
            } else {
                inv.unloadedFolderCount
            },
        )
    } else {
        asyncVisible ?: InventoryVisibleEntries(
            isGlobalSearch = filterState.tab != InventoryTab.INBOX,
            folders = emptyList(),
            items = emptyList(),
            isRecentView = filterState.tab == InventoryTab.RECENT,
            unloadedFolderCount = if (crawlProgress.totalFolders > 0) {
                (crawlProgress.totalFolders - crawlProgress.loadedFolders).coerceAtLeast(0)
            } else {
                inv.unloadedFolderCount
            },
        )
    }
    val folders = visible.folders
    val items = visible.items
    val totalCount = folders.size + items.size
    val indexedCount = remember(inv, crawlProgress) {
        if (crawlProgress.isCrawling && crawlProgress.indexedItems > 0) {
            crawlProgress.indexedItems
        } else {
            maxOf(crawlProgress.indexedItems, inv.totalLoadedItemCount())
        }
    }
    val isLoaded = (filterState.tab != InventoryTab.ALL || visible.isGlobalSearch || visible.isRecentView || current in inv.loaded) && !loading && error == null

    fun triggerManualRefresh(folderId: UUID) {
        if (folderId == current) {
            forceRefreshNonce++
            return
        }
        uiScope.launch {
            loading = true
            error = null
            canRetryInventoryLoad = false
            try {
                host.session.fetchInventoryFolder(folderId, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: defaultLoadError
                canRetryInventoryLoad = true
            } finally {
                loading = false
            }
        }
    }

    // Start throttled background folder crawl while InventoryScreen is open; stop on dispose.
    DisposableEffect(host.session) {
        host.session.startInventoryCrawl()
        onDispose {
            host.session.stopInventoryCrawl()
        }
    }

    // Eagerly load Inbox (typeDefault == 50) or Current Outfit (typeDefault == 46) when those tabs are opened or invalidated.
    val eagerTabTargetFolderId = InventoryActionLogic.eagerLoadTargetFolderId(inv, filterState.tab)
    LaunchedEffect(filterState.tab, eagerTabTargetFolderId, eagerTabTargetFolderId != null && eagerTabTargetFolderId in inv.loaded) {
        val targetFolderId = eagerTabTargetFolderId ?: return@LaunchedEffect
        if (targetFolderId in inv.loaded) return@LaunchedEffect
        loading = true
        error = null
        try {
            host.session.fetchInventoryFolder(targetFolderId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: defaultLoadError
        } finally {
            loading = false
        }
    }

    fun handlePrimaryItemTap(item: InventoryItem) {
        val resolved = inv.resolveItem(item)
        when (InventoryActionLogic.primaryTapDecision(inv, item)) {
            InventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM -> confirmLandmarkTeleport = resolved

            InventoryPrimaryTapDecision.OPEN_NOTECARD_READER -> {
                notecardReloadNonce = 0
                readingNotecard = resolved
            }

            InventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW -> previewingTexture = resolved

            InventoryPrimaryTapDecision.OPEN_LINKED_FOLDER -> {
                val targetFolderId = inv.resolveLinkedFolderId(item)
                if (targetFolderId != null) {
                    clearSearchAndFilters()
                    host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                    path = inv.navigationPathTo(targetFolderId)
                } else {
                    activeSheetTarget = InventoryTarget.Item(item)
                }
            }

            InventoryPrimaryTapDecision.OPEN_SCRIPT_EDITOR -> editingScript = resolved

            InventoryPrimaryTapDecision.OPEN_ACTION_SHEET -> activeSheetTarget = InventoryTarget.Item(item)
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose {
            host.worldInput.textInputFocused = false
        }
    }

    PredictiveBackContentHost(
        enabled = inventoryBackEnabled,
        previewEnabled = !mutationBusy,
        onBack = handleInventoryBack,
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (selectionState.isMultiSelectMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 2.dp)
                            .testTag("inventory_multi_select_toolbar"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { selectionState = selectionState.exitMultiSelect() },
                            enabled = !mutationBusy,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("inventory_multi_select_close"),
                        ) {
                            Icon(
                                Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.inventory_multi_select_done),
                            )
                        }
                        Text(
                            text = pluralStringResource(
                                R.plurals.inventory_multi_select_count,
                                selectionState.selectedCount,
                                selectionState.selectedCount,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                                .testTag("inventory_multi_select_count"),
                        )
                        val selectableVisibleIds = remember(inv, folders, items) {
                            buildList {
                                folders.forEach { folder ->
                                    if (!InventoryActionLogic.isProtectedForBulkDelete(inv, folder)) {
                                        add(folder.id)
                                    }
                                }
                                items.forEach { add(it.id) }
                            }
                        }
                        ThemedButton(
                            onClick = {
                                selectionState = selectionState.selectAll(selectableVisibleIds)
                            },
                            enabled = !mutationBusy && selectableVisibleIds.isNotEmpty(),
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_multi_select_select_all"),
                        ) {
                            Icon(Icons.Filled.SelectAll, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.inventory_multi_select_select_all))
                        }
                        if (selectionState.hasSelection) {
                            ThemedButton(
                                onClick = { selectionState = selectionState.clearSelection() },
                                enabled = !mutationBusy,
                                variant = ThemedButtonVariant.TEXT,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("inventory_multi_select_clear"),
                            ) {
                                Text(stringResource(R.string.inventory_multi_select_clear))
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasActiveSearch || (filterState.tab == InventoryTab.ALL && path.isNotEmpty())) {
                            IconButton(
                                onClick = {
                                    if (hasActiveSearch) {
                                        clearSearchAndFilters()
                                    } else {
                                        clearActiveSelection()
                                        path = path.dropLast(1)
                                    }
                                },
                                enabled = !mutationBusy,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = if (hasActiveSearch) "Clear search" else "Up",
                                )
                            }
                        }
                        Column(
                            modifier = Modifier
                                .padding(start = 8.dp, end = 4.dp)
                                .weight(1f),
                        ) {
                            Text(
                                text = when {
                                    visible.isRecentView -> "Recent Items"

                                    filterState.tab == InventoryTab.ALL && !visible.isGlobalSearch && path.isNotEmpty() ->
                                        currentFolder?.name ?: "Inventory"

                                    visible.isGlobalSearch && filterQuery.isNotBlank() -> "Search Results"

                                    else -> "Inventory"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (loading || mutationBusy) {
                                LinkpointLoadingState(
                                    layout = LinkpointLoadingLayout.Inline,
                                    size = 14.dp,
                                    label = stringResource(R.string.loading_folder_contents),
                                )
                            } else if (crawlProgress.isCrawling && crawlProgress.totalFolders > 0) {
                                Text(
                                    text = stringResource(
                                        R.string.inventory_indexing_progress,
                                        crawlProgress.loadedFolders,
                                        crawlProgress.totalFolders,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (isLoaded) {
                                val baseCount = pluralStringResource(R.plurals.inventory_folder_item_count, totalCount, totalCount)
                                val indexedLabel = pluralStringResource(R.plurals.inventory_indexed_count, indexedCount, indexedCount)
                                val countAnnouncement = if (filterState.tab == InventoryTab.ALL && !visible.isGlobalSearch) {
                                    baseCount
                                } else if (visible.isGlobalSearch && filterQuery.isNotBlank()) {
                                    "$baseCount · $indexedLabel"
                                } else {
                                    indexedLabel
                                }
                                Text(
                                    text = countAnnouncement,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics {
                                        liveRegion = LiveRegionMode.Polite
                                        contentDescription = countAnnouncement
                                    },
                                )
                            }
                        }
                        IconButton(
                            onClick = { selectionState = selectionState.enterMultiSelect() },
                            enabled = !mutationBusy && (folders.isNotEmpty() || items.isNotEmpty()),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("inventory_multi_select_toggle"),
                        ) {
                            Icon(
                                Icons.Filled.Checklist,
                                contentDescription = stringResource(R.string.inventory_multi_select_toggle),
                            )
                        }
                        IconButton(
                            onClick = { triggerManualRefresh(current) },
                            enabled = !loading && !mutationBusy,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("inventory_refresh"),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.commerce_linden_payment_modal_refresh))
                        }
                        if (!visible.isGlobalSearch && !visible.isRecentView && isTrashRoot) {
                            IconButton(
                                onClick = { confirmEmptyTrash = true },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("inventory_empty_trash"),
                            ) {
                                Icon(Icons.Filled.DeleteSweep, contentDescription = "Empty Trash")
                            }
                        } else if (!visible.isGlobalSearch && !visible.isRecentView && !isInTrashSubtree && !isInCurrentOutfitSubtree) {
                            IconButton(
                                onClick = { notecardEditorMode = NotecardEditMode.Create(current) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("inventory_new_notecard"),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = "New Notecard")
                            }
                            IconButton(
                                onClick = { showAssetUpload = true },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("inventory_upload_asset"),
                            ) {
                                Icon(Icons.Filled.CloudUpload, contentDescription = "Upload local asset")
                            }
                            IconButton(
                                onClick = {
                                    newFolderName = ""
                                    createFolderParentId = current
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("inventory_new_folder"),
                            ) {
                                Icon(Icons.Filled.CreateNewFolder, contentDescription = "New Folder")
                            }
                        }
                    }
                }
                val breadcrumbFolders = remember(inv, current) { inv.folderBreadcrumbFolders(current) }
                if (filterState.tab == InventoryTab.ALL && breadcrumbFolders.isNotEmpty()) {
                    val breadcrumbScroll = rememberScrollState()
                    LaunchedEffect(current, breadcrumbFolders.size) {
                        breadcrumbScroll.animateScrollTo(breadcrumbScroll.maxValue)
                    }
                    val breadcrumbText = remember(inv, current) { inv.folderBreadcrumb(current) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(breadcrumbScroll)
                            .padding(horizontal = 12.dp, vertical = 2.dp)
                            .semantics { contentDescription = "Current folder path: $breadcrumbText" }
                            .testTag("inventory_breadcrumb_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        breadcrumbFolders.forEachIndexed { index, folder ->
                            val isCurrentSegment = index == breadcrumbFolders.lastIndex
                            if (index > 0) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = folder.name.ifBlank { "My Inventory" },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isCurrentSegment) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrentSegment) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clickable(enabled = !mutationBusy, role = Role.Button) {
                                        clearActiveSelection()
                                        if (hasActiveSearch) {
                                            clearSearchAndFilters()
                                        }
                                        path = inv.navigationPathTo(folder.id)
                                    }
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                                    .testTag("inventory_breadcrumb_${folder.id}"),
                            )
                        }
                    }
                }
                ThemedTextField(
                    value = filterQuery,
                    onValueChange = {
                        clearActiveSelection()
                        filterQuery = it
                    },
                    enabled = !mutationBusy,
                    placeholder = {
                        val allFoldersIndexed = !crawlProgress.isCrawling &&
                            crawlProgress.totalFolders > 0 &&
                            crawlProgress.loadedFolders >= crawlProgress.totalFolders
                        val placeholderRes = if (allFoldersIndexed) {
                            R.string.inventory_search_placeholder
                        } else {
                            R.string.social_info_search_loaded_folders_items
                        }
                        Text(
                            text = stringResource(placeholderRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (filterQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { clearSearchAndFilters() },
                                enabled = !mutationBusy,
                            ) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("inventory_search_input"),
                )
                // Time window chips (in Recent mode) + Sort order toggle (A-Z / Newest)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (visible.isRecentView) {
                        for (window in RecentTimeWindow.entries) {
                            val selected = recentWindow == window
                            ThemedChip(
                                selected = selected,
                                enabled = !mutationBusy,
                                onClick = {
                                    clearActiveSelection()
                                    recentWindow = window
                                },
                                label = { Text(window.label, maxLines = 1) },
                                shape = CircleShape,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("inventory_recent_window_${window.name.lowercase()}"),
                            )
                        }
                    }
                    ThemedChip(
                        selected = sortOrder == InventorySortOrder.NEWEST_FIRST,
                        enabled = !mutationBusy,
                        onClick = {
                            sortOrder = if (sortOrder == InventorySortOrder.NEWEST_FIRST) {
                                InventorySortOrder.NAME_ASC
                            } else {
                                InventorySortOrder.NEWEST_FIRST
                            }
                        },
                        label = {
                            Text(
                                text = stringResource(
                                    if (sortOrder == InventorySortOrder.NEWEST_FIRST) {
                                        R.string.social_info_inventory_sort_newest
                                    } else {
                                        R.string.social_info_inventory_sort_alpha
                                    },
                                ),
                                maxLines = 1,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (sortOrder == InventorySortOrder.NEWEST_FIRST) {
                                    Icons.Filled.ArrowDownward
                                } else {
                                    Icons.Filled.SortByAlpha
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        shape = CircleShape,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_sort_toggle"),
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("inventory_filter_chips"),
                ) {
                    val assetChipItems = listOf(
                        InventoryAssetFilter.ALL to R.string.social_info_filter_all,
                        InventoryAssetFilter.CLOTHING to R.string.inventory_filter_clothing,
                        InventoryAssetFilter.OBJECTS to R.string.inventory_filter_objects,
                        InventoryAssetFilter.LANDMARKS to R.string.inventory_filter_landmarks,
                        InventoryAssetFilter.NOTECARDS to R.string.inventory_filter_notecards,
                        InventoryAssetFilter.TEXTURES to R.string.inventory_filter_textures,
                        InventoryAssetFilter.ANIMATIONS to R.string.inventory_filter_animations,
                        InventoryAssetFilter.SETTINGS to R.string.inventory_filter_settings,
                    )
                    items(assetChipItems, key = { "asset_${it.first.name}" }) { (assetFilter, labelRes) ->
                        val selected = filterState.assetFilter == assetFilter && (assetFilter != InventoryAssetFilter.ALL || selectedAssetTypes.isEmpty())
                        ThemedChip(
                            selected = selected,
                            enabled = !mutationBusy,
                            onClick = {
                                clearActiveSelection()
                                baseFilterState = baseFilterState.copy(assetFilter = assetFilter)
                                if (assetFilter == InventoryAssetFilter.ALL) {
                                    selectedAssetTypes = emptySet()
                                }
                            },
                            label = { Text(stringResource(labelRes)) },
                            leadingIcon = if (selected && assetFilter != InventoryAssetFilter.ALL) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_filter_${assetFilter.name.lowercase()}"),
                        )
                    }
                    val extraTypeChips = InventoryActionLogic.ASSET_TYPE_FILTER_CHIPS.filter {
                        it.assetType == InventoryActionLogic.ASSET_GESTURE ||
                            it.assetType == InventoryActionLogic.ASSET_SCRIPT ||
                            it.assetType == InventoryActionLogic.ASSET_SOUND
                    }
                    items(extraTypeChips, key = { "type_${it.assetType}" }) { chip ->
                        val selected = chip.assetType in selectedAssetTypes
                        ThemedChip(
                            selected = selected,
                            enabled = !mutationBusy,
                            onClick = {
                                clearActiveSelection()
                                selectedAssetTypes = if (selected) {
                                    selectedAssetTypes - chip.assetType
                                } else {
                                    selectedAssetTypes + chip.assetType
                                }
                            },
                            label = { Text(chip.label, maxLines = 1) },
                            leadingIcon = if (selected) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_type_chip_${chip.label.lowercase()}"),
                        )
                    }
                    val permChipItems = listOf(
                        InventoryPermissionFilter.TRANSFERABLE to R.string.inventory_filter_transfer,
                        InventoryPermissionFilter.COPYABLE to R.string.inventory_filter_copy,
                        InventoryPermissionFilter.MODIFIABLE to R.string.inventory_filter_modify,
                    )
                    items(permChipItems, key = { "perm_${it.first.name}" }) { (permFilter, labelRes) ->
                        val selected = permFilter in filterState.permissionFilters
                        ThemedChip(
                            selected = selected,
                            enabled = !mutationBusy,
                            onClick = {
                                clearActiveSelection()
                                val next = if (selected) {
                                    baseFilterState.permissionFilters - permFilter
                                } else {
                                    baseFilterState.permissionFilters + permFilter
                                }
                                baseFilterState = baseFilterState.copy(permissionFilters = next)
                            },
                            label = { Text(stringResource(labelRes)) },
                            leadingIcon = if (selected) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else {
                                null
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                        )
                    }
                    item(key = "include_trash") {
                        ThemedChip(
                            selected = filterState.includeTrash,
                            enabled = !mutationBusy,
                            onClick = {
                                clearActiveSelection()
                                baseFilterState = baseFilterState.copy(includeTrash = !baseFilterState.includeTrash)
                            },
                            label = { Text(stringResource(R.string.social_info_include_trash)) },
                            leadingIcon = if (filterState.includeTrash) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_filter_include_trash"),
                        )
                    }
                }
                val sectionLabelRes = when (filterState.tab) {
                    InventoryTab.INBOX -> R.string.inventory_section_received_items
                    InventoryTab.RECENT -> R.string.inventory_section_recent
                    InventoryTab.WORN -> R.string.inventory_section_worn
                    InventoryTab.ALL -> null
                }
                if (sectionLabelRes != null) {
                    Text(
                        text = stringResource(sectionLabelRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (visible.unloadedFolderCount > 0 && (visible.isRecentView || visible.isGlobalSearch || selectedAssetTypes.isNotEmpty())) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.social_info_inventory_loaded_only,
                                visible.unloadedFolderCount,
                                visible.unloadedFolderCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ThemedButton(
                            onClick = {
                                val nextFolder = if (current !in inv.loaded) {
                                    current
                                } else {
                                    inv.folders.keys.firstOrNull { it !in inv.loaded } ?: current
                                }
                                triggerManualRefresh(nextFolder)
                            },
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_unloaded_refresh"),
                        ) {
                            Text(stringResource(R.string.commerce_linden_payment_modal_refresh))
                        }
                    }
                }
                InventoryUnpackStatusBanner(host = host)
                val wearableCountInFolder = remember(inv, items, visible.isGlobalSearch, visible.isRecentView) {
                    if (visible.isGlobalSearch || visible.isRecentView) {
                        0
                    } else {
                        items.count { InventoryActionLogic.isWearableOrAttachable(inv, it) }
                    }
                }
                if (wearableCountInFolder > 0 && !isInTrashSubtree && !isInCurrentOutfitSubtree) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedHudChip(
                            label = "Replace ($wearableCountInFolder)",
                            icon = Icons.Filled.Checkroom,
                            active = true,
                            onClick = {
                                val folderName = currentFolder?.name ?: "folder"
                                uiScope.launch {
                                    val result = host.session.wearOutfitFolderResult(current, replace = true)
                                    outfitNotice = InventoryActionLogic.formatOutfitActionResult(result) { ok ->
                                        if (ok.itemCount > 0) {
                                            "Wearing ${ok.itemCount} outfit item${if (ok.itemCount == 1) "" else "s"} from \"$folderName\"."
                                        } else {
                                            "No wearable or attachable items found in \"$folderName\"."
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("inventory_wear_current_folder"),
                        )
                        ThemedHudChip(
                            label = "Add ($wearableCountInFolder)",
                            icon = Icons.Filled.Layers,
                            onClick = {
                                val folderName = currentFolder?.name ?: "folder"
                                uiScope.launch {
                                    val result = host.session.wearOutfitFolderResult(current, replace = false)
                                    outfitNotice = InventoryActionLogic.formatOutfitActionResult(result) { ok ->
                                        if (ok.itemCount > 0) {
                                            "Added ${ok.itemCount} outfit item${if (ok.itemCount == 1) "" else "s"} from \"$folderName\"."
                                        } else {
                                            "No wearable or attachable items found in \"$folderName\"."
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("inventory_add_current_folder"),
                        )
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    modifier = Modifier.padding(top = 4.dp),
                )
                outfitNotice?.let { note ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                        )
                        ThemedButton(onClick = { outfitNotice = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.social_info_dismiss)) }
                    }
                }
                error?.let { errText ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text(
                            text = errText,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        if (canRetryInventoryLoad) {
                            ThemedButton(
                                onClick = { inventoryLoadAttempt++ },
                                modifier = Modifier.align(Alignment.End).testTag("inventory_retry_load"),
                                variant = ThemedButtonVariant.TEXT,
                            ) { Text(stringResource(R.string.action_retry)) }
                        }
                    }
                }
                if (bulkFailureDetails.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("inventory_bulk_error_banner"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.inventory_bulk_errors_heading),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            ThemedButton(
                                onClick = { bulkFailureDetails = emptyList() },
                                variant = ThemedButtonVariant.TEXT,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("inventory_bulk_error_dismiss"),
                            ) {
                                Text(stringResource(R.string.social_info_dismiss))
                            }
                        }
                        bulkFailureDetails.take(5).forEach { reason ->
                            Text(
                                text = reason,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                if (folders.isEmpty() && items.isEmpty() && !loading && error == null) {
                    val q = filterQuery.trim()
                    val emptyMessage = when {
                        q.isNotEmpty() || filterState.hasActiveItemFilter || selectedAssetTypes.isNotEmpty() ->
                            stringResource(R.string.inventory_empty_filtered)

                        filterState.tab == InventoryTab.RECENT -> stringResource(R.string.inventory_empty_recent)

                        filterState.tab == InventoryTab.WORN -> stringResource(R.string.inventory_empty_worn)

                        filterState.tab == InventoryTab.INBOX -> stringResource(R.string.inventory_empty_inbox)

                        else -> stringResource(R.string.inventory_folder_empty)
                    }
                    LinkpointStateBlock(
                        message = emptyMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        items(folders, key = { "folder_${it.id}" }) { f ->
                            FolderRow(
                                folder = f,
                                inv = inv,
                                showLocation = visible.isGlobalSearch,
                                isMultiSelectMode = selectionState.isMultiSelectMode,
                                isSelected = f.id in selectionState.selectedIds,
                                busy = mutationBusy,
                                onOpen = {
                                    clearActiveSelection()
                                    if (filterState.tab != InventoryTab.ALL) {
                                        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                                        path = inv.navigationPathTo(f.id)
                                        filterQuery = ""
                                    } else if (visible.isGlobalSearch) {
                                        path = inv.navigationPathTo(f.id)
                                        clearSearchAndFilters()
                                    } else {
                                        path = path + f.id
                                    }
                                },
                                onOpenActions = { activeSheetTarget = InventoryTarget.Folder(f) },
                                onToggleSelect = { selectionState = selectionState.toggle(f.id) },
                                onEnterMultiSelect = { selectionState = selectionState.enterMultiSelect(f.id) },
                            )
                        }
                        items(items, key = { "item_${it.id}" }) { i ->
                            ItemRow(
                                item = i,
                                inv = inv,
                                showLocation = visible.isGlobalSearch || visible.isRecentView,
                                relativeAge = if (visible.isRecentView) {
                                    InventoryActionLogic.formatRelativeAge(i.creationDate, nowEpochSec)
                                } else {
                                    null
                                },
                                wornWearable = InventoryActionLogic.findWornWearable(inv, i, wornWearables),
                                isAttached = InventoryActionLogic.isItemAttached(i, inv, wornAttachmentIds),
                                isMultiSelectMode = selectionState.isMultiSelectMode,
                                isSelected = i.id in selectionState.selectedIds,
                                busy = mutationBusy,
                                onPrimaryTap = { handlePrimaryItemTap(i) },
                                onOpenActions = { activeSheetTarget = InventoryTarget.Item(i) },
                                onToggleSelect = { selectionState = selectionState.toggle(i.id) },
                                onEnterMultiSelect = { selectionState = selectionState.enterMultiSelect(i.id) },
                            )
                        }
                    }
                }
                if (selectionState.isMultiSelectMode && selectedTargets.isNotEmpty()) {
                    InventoryBulkActionBar(
                        capabilities = bulkCaps,
                        busy = mutationBusy,
                        progress = bulkProgress,
                        progressVerb = bulkActionVerb,
                        onMove = {
                            showBulkMovePicker = true
                        },
                        onDeleteToTrash = { confirmBulkDelete = true },
                        onRestoreFromTrash = {
                            val folderIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
                            val itemIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item?.id }
                            runBulkOperation(bulkVerbRestoring, bulkPastRestored) { onProgress ->
                                host.session.restoreInventoryTargetsBulkAsync(
                                    folderIds = folderIds,
                                    itemIds = itemIds,
                                    onProgress = onProgress,
                                )
                            }
                        },
                        onDeletePermanently = { confirmBulkPermanentDelete = true },
                        onWearOrAdd = {
                            val wearItems = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item }
                            runBulkOperation(bulkVerbWearing, bulkPastWorn) { onProgress ->
                                host.session.wearOrAddItemsBulkAsync(wearItems, onProgress = onProgress)
                            }
                        },
                        onDetach = {
                            val detachItems = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item }
                            runBulkOperation(bulkVerbDetaching, bulkPastDetached) { onProgress ->
                                host.session.detachItemsBulkAsync(detachItems, onProgress = onProgress)
                            }
                        },
                        onShare = { showBulkSharePicker = true },
                    )
                }
            }
            if (hostSnack == null) {
                LinkpointSnackbarHost(
                    hostState = fallbackSnack,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }

    var confirmApplySettingsParcel by remember { mutableStateOf<InventoryItem?>(null) }

    // Long-press / More contextual ModalBottomSheet for folders & items
    activeSheetTarget?.let { target ->
        InventoryActionBottomSheet(
            target = target,
            inv = inv,
            host = host,
            onDismiss = { activeSheetTarget = null },
            onPrimaryLandmarkTeleport = { item ->
                activeSheetTarget = null
                confirmLandmarkTeleport = item
            },
            onPrimaryReadNotecard = { item ->
                activeSheetTarget = null
                notecardReloadNonce = 0
                readingNotecard = item
            },
            onPreviewTexture = { item ->
                activeSheetTarget = null
                previewingTexture = item
            },
            onEditNotecard = { item ->
                activeSheetTarget = null
                editingNotecardReloadNonce = 0
                editingNotecardError = null
                editingNotecardItem = item
            },
            onNewNotecard = { folderId ->
                activeSheetTarget = null
                notecardEditorMode = NotecardEditMode.Create(folderId)
            },
            onWearFolderOutfit = { folder, replace ->
                activeSheetTarget = null
                uiScope.launch {
                    val result = host.session.wearOutfitFolderResult(folder.id, replace = replace)
                    outfitNotice = InventoryActionLogic.formatOutfitActionResult(result) { ok ->
                        val verb = if (replace) "Wearing" else "Added"
                        if (ok.itemCount > 0) {
                            "$verb ${ok.itemCount} outfit item${if (ok.itemCount == 1) "" else "s"} from \"${folder.name}\"."
                        } else {
                            "No wearable or attachable items found in \"${folder.name}\"."
                        }
                    }
                }
            },
            onOpenAttachmentPicker = { item ->
                activeSheetTarget = null
                attachPickerItem = item
            },
            onOutfitNotice = { message -> outfitNotice = message },
            onOutfitError = { message -> error = message },
            onUnpackBox = { item ->
                activeSheetTarget = null
                host.unpackBoxItem(item)
            },
            onRezItem = { item ->
                activeSheetTarget = null
                val result = host.session.rezInventoryItemResult(item)
                outfitNotice = InventoryActionLogic.formatOutfitActionResult(result) { ok ->
                    ok.detail?.takeIf { it.isNotBlank() } ?: "Rezzed ${item.name} in world."
                }
            },
            onAddAnimationToAo = { item ->
                activeSheetTarget = null
                addToAoItem = item
            },
            onCreateSubfolder = { parentId ->
                activeSheetTarget = null
                newFolderName = ""
                createFolderParentId = parentId
            },
            onRename = { t ->
                activeSheetTarget = null
                renameText = t.name
                renamingTarget = t
            },
            onMove = { t ->
                activeSheetTarget = null
                movingTarget = t
            },
            onCopy = { item ->
                activeSheetTarget = null
                copyingTarget = item
            },
            onShare = { t ->
                activeSheetTarget = null
                sharingTarget = t
            },
            onProperties = { item ->
                activeSheetTarget = null
                propertiesFeedback = AsyncActionFeedback.Idle
                propertiesItem = item
            },
            onCreateLink = { item ->
                activeSheetTarget = null
                linkingTarget = item
            },
            onRestoreFromTrash = { t ->
                activeSheetTarget = null
                runMutation("restore from Trash") {
                    val destId = when (t) {
                        is InventoryTarget.Folder -> host.session.restoreFolderFromTrashAsync(t.folder.id)
                        is InventoryTarget.Item -> host.session.restoreFromTrashAsync(t.item.id)
                    }
                    val destLabel = host.session.inventory.value.folders[destId]?.name?.ifBlank { "My Inventory" } ?: "My Inventory"
                    outfitNotice = "Restored \"${t.name}\" to $destLabel."
                }
            },
            onMoveToTrash = { t ->
                activeSheetTarget = null
                runMutation("move to Trash") {
                    when (t) {
                        is InventoryTarget.Folder -> host.session.trashInventoryFolderAsync(t.folder.id)
                        is InventoryTarget.Item -> host.session.trashInventoryItemAsync(t.item.id)
                    }
                }
            },
            onDeletePermanentlyRequest = { t ->
                activeSheetTarget = null
                confirmPermanentDelete = t
            },
            onEmptyTrashRequest = {
                activeSheetTarget = null
                confirmEmptyTrash = true
            },
            onApplySettingsLocally = { item ->
                activeSheetTarget = null
                uiScope.launch {
                    try {
                        val applied = host.applyInventorySettingsLocally(item)
                        outfitNotice = if (applied != null) {
                            "Applied \"${item.name}\" locally."
                        } else {
                            "Environment changes are restricted by RLVa."
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        outfitNotice = e.message ?: "Could not apply Settings asset."
                    }
                }
            },
            onApplySettingsToParcelRequest = { item ->
                activeSheetTarget = null
                confirmApplySettingsParcel = item
            },
            onOpenSettingsInEepEditor = { item ->
                activeSheetTarget = null
                if (!host.session.rlva.canSetEnvironment()) {
                    outfitNotice = "Environment changes are restricted by RLVa."
                } else {
                    host.openEepEditorWithSettingsItem(item)
                }
            },
            onUseSharedEnvironment = {
                activeSheetTarget = null
                if (!host.session.rlva.canSetEnvironment()) {
                    outfitNotice = "Environment changes are restricted by RLVa."
                } else {
                    host.useSharedEnvironment()
                    outfitNotice = "Restored shared region/parcel environment."
                }
            },
        )
    }

    confirmApplySettingsParcel?.let { settingsItem ->
        val parcel by host.session.parcel.collectAsState()
        val parcelName = parcel?.name?.takeIf { it.isNotBlank() } ?: "Current Parcel"
        ThemedDialog(
            title = stringResource(R.string.inventory_settings_confirm_parcel_title),
            onDismissRequest = { confirmApplySettingsParcel = null },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmApplySettingsParcel = null },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_settings_parcel_cancel"),
                ) {
                    Text(stringResource(R.string.world_eep_editor_confirm_cancel))
                }
            },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        val targetParcelId = parcel?.localId
                        confirmApplySettingsParcel = null
                        val resolved = inv.resolveItem(settingsItem)
                        val assetId = resolved.assetId?.takeUnless { it.mostSignificantBits == 0L && it.leastSignificantBits == 0L }
                        if (targetParcelId == null) {
                            outfitNotice = "No active parcel found."
                        } else if (assetId == null) {
                            outfitNotice = "This Settings item has no valid asset UUID."
                        } else {
                            uiScope.launch {
                                try {
                                    val _ = host.session.applySettingsAssetToGrid(assetId, parcelLocalId = targetParcelId)
                                    host.setPhototoolsSkyPreset(preset = "Region", activeAssetId = null)
                                    outfitNotice = "Applied \"${settingsItem.name}\" to $parcelName."
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    outfitNotice = e.message ?: "Parcel EEP update failed."
                                }
                            }
                        }
                    },
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_settings_parcel_confirm"),
                ) {
                    Text(stringResource(R.string.world_eep_editor_confirm_apply))
                }
            },
        ) {
            Text(
                stringResource(
                    R.string.inventory_settings_confirm_parcel_body,
                    settingsItem.name,
                    parcelName,
                ),
            )
        }
    }

    // Share Item / Folder Resident Picker Dialog
    sharingTarget?.let { target ->
        val shareCaps = remember(inv, target) { InventoryActionLogic.capabilitiesFor(inv, target) }
        val shareFailedMsg = stringResource(R.string.inventory_share_failed)
        val shareSuccessTemplate = stringResource(R.string.inventory_share_success, target.name, "%s")
        ResidentPickerDialog(
            target = target,
            requiresNoCopyConfirm = shareCaps.requiresNoCopyTransferConfirm,
            host = host,
            onDismiss = { sharingTarget = null },
            onConfirmShare = { recipientId, recipientName ->
                sharingTarget = null
                try {
                    when (target) {
                        is InventoryTarget.Item -> host.session.shareInventoryItem(target.item.id, recipientId, recipientName)
                        is InventoryTarget.Folder -> host.session.shareInventoryFolder(target.folder.id, recipientId, recipientName)
                    }
                    outfitNotice = shareSuccessTemplate.replace("%s", recipientName)
                } catch (e: Exception) {
                    error = e.message ?: shareFailedMsg
                }
            },
        )
    }

    // Item Properties Modal Bottom Sheet
    propertiesItem?.let { item ->
        val latestItem = inv.findItem(item.id) ?: item
        val savedMsg = stringResource(R.string.inventory_properties_saved, latestItem.name)
        val saveFailedMsg = stringResource(R.string.inventory_properties_save_failed)
        val copiedUuidTemplate = stringResource(R.string.inventory_properties_copied_uuid, "%s")
        InventoryPropertiesSheet(
            item = latestItem,
            inv = inv,
            host = host,
            saving = mutationBusy,
            actionFeedback = propertiesFeedback,
            onDismissFeedback = { propertiesFeedback = AsyncActionFeedback.Idle },
            onDismiss = {
                propertiesItem = null
                propertiesFeedback = AsyncActionFeedback.Idle
            },
            onSave = { update ->
                propertiesFeedback = AsyncActionFeedback.Idle
                runMutation("save item properties") {
                    try {
                        host.session.updateInventoryItemPropertiesAsync(latestItem.id, update)
                        propertiesItem = null
                        propertiesFeedback = AsyncActionFeedback.Idle
                        outfitNotice = savedMsg
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        propertiesFeedback = AsyncActionFeedback.Error(e.message ?: saveFailedMsg)
                    }
                }
            },
            onCopiedUuid = { label ->
                outfitNotice = copiedUuidTemplate.replace("%s", label)
            },
        )
    }

    // Create Folder Dialog
    createFolderParentId?.let { parentId ->
        val parentName = inv.folders[parentId]?.name ?: "Inventory"
        ThemedDialog(
            title = stringResource(R.string.social_info_new_folder),
            onDismissRequest = { createFolderParentId = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        val nameToCreate = newFolderName
                        createFolderParentId = null
                        runMutation("create folder") {
                            host.session.createInventoryFolderAsync(parentId, nameToCreate)
                        }
                    },
                    enabled = newFolderName.isNotBlank(),
                ) { Text(stringResource(R.string.social_info_create)) }
            },
            dismissButton = {
                ThemedButton(onClick = { createFolderParentId = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.social_info_inside_folder, parentName),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ThemedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text(stringResource(R.string.social_info_folder_name)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("inventory_new_folder_name_input"),
                )
            }
        }
    }

    // Rename Folder or Item Dialog
    renamingTarget?.let { target ->
        val isFolder = target is InventoryTarget.Folder
        ThemedDialog(
            title = if (isFolder) "Rename Folder" else "Rename Item",
            onDismissRequest = { renamingTarget = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        val updatedName = renameText
                        renamingTarget = null
                        runMutation("rename") {
                            when (target) {
                                is InventoryTarget.Folder -> host.session.renameInventoryFolderAsync(target.folder.id, updatedName)
                                is InventoryTarget.Item -> host.session.renameInventoryItemAsync(target.item.id, updatedName)
                            }
                        }
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text(stringResource(R.string.social_info_save)) }
            },
            dismissButton = {
                ThemedButton(onClick = { renamingTarget = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            ThemedTextField(
                value = renameText,
                onValueChange = { renameText = it },
                label = { Text(stringResource(R.string.social_info_new_name)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("inventory_rename_input"),
            )
        }
    }

    // Move Folder or Item Destination Picker Dialog
    movingTarget?.let { target ->
        val movingFolderId = (target as? InventoryTarget.Folder)?.folder?.id
        val currentParentId = when (target) {
            is InventoryTarget.Folder -> target.folder.parentId
            is InventoryTarget.Item -> target.item.parentId
        }
        val candidateFolders = remember(inv, movingFolderId) {
            inv.eligibleMoveTargets(movingFolderId)
        }
        InventoryDestinationFolderPickerDialog(
            title = stringResource(R.string.social_info_move_named, target.name),
            inv = inv,
            worldInput = host.worldInput,
            candidateFolders = candidateFolders,
            currentParentId = currentParentId,
            disableCurrentParent = true,
            filterTestTag = "inventory_move_folder_filter",
            onSelectFolder = { dest ->
                movingTarget = null
                runMutation("move") {
                    when (target) {
                        is InventoryTarget.Folder -> host.session.moveInventoryFolderAsync(target.folder.id, dest.id)
                        is InventoryTarget.Item -> host.session.moveInventoryItemAsync(target.item.id, dest.id)
                    }
                }
            },
            onDismiss = { movingTarget = null },
        )
    }

    // Copy Item Destination Picker Dialog (reuses folder picker pattern)
    copyingTarget?.let { item ->
        val candidateFolders = remember(inv) {
            inv.eligibleMoveTargets(movingFolderId = null)
        }
        InventoryDestinationFolderPickerDialog(
            title = stringResource(R.string.social_info_copy_named, item.name),
            inv = inv,
            worldInput = host.worldInput,
            candidateFolders = candidateFolders,
            currentParentId = item.parentId,
            filterTestTag = "inventory_copy_folder_filter",
            onSelectFolder = { dest ->
                copyingTarget = null
                val destLabel = dest.name.ifBlank { "My Inventory" }
                runMutation("copy") {
                    host.session.copyInventoryItemAsync(item.id, dest.id)
                    outfitNotice = "Copied \"${item.name}\" to $destLabel."
                }
            },
            onDismiss = { copyingTarget = null },
        )
    }

    // Create Link Destination Picker Dialog
    linkingTarget?.let { item ->
        val candidateFolders = remember(inv) {
            inv.eligibleMoveTargets(movingFolderId = null)
        }
        InventoryDestinationFolderPickerDialog(
            title = stringResource(R.string.social_info_create_link_for, item.name),
            inv = inv,
            worldInput = host.worldInput,
            candidateFolders = candidateFolders,
            currentParentId = item.parentId,
            filterTestTag = "inventory_link_folder_filter",
            onSelectFolder = { dest ->
                linkingTarget = null
                val destLabel = dest.name.ifBlank { "My Inventory" }
                runMutation("create link") {
                    host.session.createInventoryLinkAsync(item.id, dest.id)
                    outfitNotice = "Created link to \"${item.name}\" in $destLabel."
                }
            },
            onDismiss = { linkingTarget = null },
        )
    }

    // Permanent Deletion Confirmation Dialog
    confirmPermanentDelete?.let { target ->
        ThemedDialog(
            title = stringResource(R.string.social_info_delete_permanently),
            onDismissRequest = { confirmPermanentDelete = null },
            confirmButton = {
                ThemedButton(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmPermanentDelete = null
                        runMutation("delete") {
                            when (target) {
                                is InventoryTarget.Folder -> host.session.removeInventoryFolderAsync(target.folder.id)
                                is InventoryTarget.Item -> host.session.removeInventoryItemAsync(target.item.id)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.social_info_delete_permanently_2)) }
            },
            dismissButton = {
                ThemedButton(onClick = { confirmPermanentDelete = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(stringResource(R.string.social_info_permanently_delete_named, target.name))
        }
    }

    // Empty Trash Confirmation Dialog
    if (confirmEmptyTrash && trashId != null) {
        ThemedDialog(
            title = stringResource(R.string.social_info_empty_trash),
            onDismissRequest = { confirmEmptyTrash = false },
            confirmButton = {
                ThemedButton(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmEmptyTrash = false
                        runMutation("empty Trash") {
                            host.session.purgeInventoryFolderAsync(trashId)
                        }
                    },
                ) { Text(stringResource(R.string.social_info_empty_trash_2)) }
            },
            dismissButton = {
                ThemedButton(onClick = { confirmEmptyTrash = false }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(stringResource(R.string.social_info_permanently_delete_all_folders_and))
        }
    }

    // Landmark Teleport Confirmation Dialog
    confirmLandmarkTeleport?.let { landmark ->
        val assetId = landmark.assetId
        ThemedDialog(
            title = stringResource(R.string.social_info_teleport_to_landmark),
            onDismissRequest = { confirmLandmarkTeleport = null },
            modifier = Modifier.testTag("inventory_landmark_confirm_dialog"),
            confirmButton = {
                ThemedButton(
                    onClick = {
                        confirmLandmarkTeleport = null
                        if (assetId != null) {
                            host.session.teleportToLandmark(assetId, landmark.name)
                        }
                    },
                    enabled = assetId != null,
                ) { Text(stringResource(R.string.social_info_teleport)) }
            },
            dismissButton = {
                ThemedButton(onClick = { confirmLandmarkTeleport = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = landmark.name,
                    style = MaterialTheme.typography.titleSmall,
                )
                if (landmark.description.isNotBlank()) {
                    Text(
                        text = landmark.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (assetId == null) {
                    Text(
                        text = stringResource(R.string.social_info_landmark_no_destination_asset),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.social_info_landmark_confirm_teleport),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }

    // Notecard UTF-8 Reader Modal (with embedded SLurl extraction)
    readingNotecard?.let { notecard ->
        ThemedDialog(
            title = notecard.name,
            onDismissRequest = { readingNotecard = null },
            modifier = Modifier.testTag("inventory_notecard_reader_modal"),
            scrollableBody = false,
            confirmButton = {
                if (notecardError != null && !notecardLoading) {
                    ThemedButton(onClick = { notecardReloadNonce++ }) {
                        Text(stringResource(R.string.action_retry))
                    }
                } else if (!notecardLoading && notecardBody != null) {
                    ThemedButton(
                        onClick = {
                            val currentBody = notecardBody ?: return@ThemedButton
                            readingNotecard = null
                            notecardEditorMode = NotecardEditMode.Edit(notecard, currentBody)
                        },
                        modifier = Modifier.testTag("inventory_notecard_edit_button"),
                    ) {
                        Icon(Icons.Filled.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.social_info_edit))
                    }
                }
            },
            dismissButton = {
                ThemedButton(onClick = { readingNotecard = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.commerce_inventory_shopping_too_close)) }
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 420.dp),
            ) {
                when {
                    notecardLoading -> {
                        LinkpointLoadingState(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            layout = LinkpointLoadingLayout.Block,
                            label = "Loading notecard…",
                        )
                    }

                    notecardError != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = notecardError!!,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    else -> {
                        val body = notecardBody.orEmpty()
                        val embeddedSlurls = remember(body) { ToolsNotecardParser.extractSlurls(body) }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = body.ifEmpty { "This notecard is empty." },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (body.isEmpty()) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            }
                            if (embeddedSlurls.isNotEmpty()) {
                                HorizontalDivider()
                                ThemedSectionTitle("Embedded SLurl Destinations")
                                for (dest in embeddedSlurls) {
                                    ThemedHudChip(
                                        label = "TP: ${dest.toDisplayLabel()}",
                                        icon = Icons.Filled.TravelExplore,
                                        active = true,
                                        onClick = {
                                            readingNotecard = null
                                            host.pendingTeleportPrompt.value = dest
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

    // Inline Zoomable Texture Preview Modal
    previewingTexture?.let { texItem ->
        InventoryTexturePreviewDialog(
            host = host,
            item = texItem,
            onDismiss = { previewingTexture = null },
        )
    }

    // Inventory LSL Script Editor Modal (compiles via UpdateScriptAgent)
    editingScript?.let { scriptItem ->
        LslScriptEditorDialog(
            host = host,
            inventoryItem = scriptItem,
            onDismiss = { editingScript = null },
        )
    }

    // Loading / Error gate before opening NotecardEditorDialog for existing notecards
    editingNotecardItem?.let { card ->
        ThemedDialog(
            title = card.name,
            onDismissRequest = {
                editingNotecardItem = null
                editingNotecardError = null
            },
            modifier = Modifier.testTag("inventory_notecard_edit_load_modal"),
            confirmButton = {
                if (editingNotecardError != null && !editingNotecardLoading) {
                    ThemedButton(
                        onClick = { editingNotecardReloadNonce++ },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_notecard_edit_retry"),
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = {
                        editingNotecardItem = null
                        editingNotecardError = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.social_info_close))
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 260.dp),
            ) {
                when {
                    editingNotecardLoading -> {
                        LinkpointLoadingState(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            layout = LinkpointLoadingLayout.Block,
                            label = "Loading notecard…",
                        )
                    }

                    editingNotecardError != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("inventory_notecard_edit_load_error"),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = editingNotecardError!!,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
    }

    // Create / Edit Notecard Modal
    notecardEditorMode?.let { mode ->
        NotecardEditorDialog(
            host = host,
            mode = mode,
            onSaved = { updatedBody ->
                notecardEditorMode = null
                if (mode is NotecardEditMode.Edit) {
                    notecardBody = updatedBody
                }
            },
            onDismiss = { notecardEditorMode = null },
        )
    }

    // Add Inventory Animation to Built-in Client-Side AO
    addToAoItem?.let { animItem ->
        AddAnimationToAoDialog(
            host = host,
            item = animItem,
            onDismiss = { addToAoItem = null },
        )
    }

    // Shared Attachment Point Picker (Add vs Replace)
    attachPickerItem?.let { pendingAttach ->
        AttachmentPointPickerDialog(
            itemName = pendingAttach.name,
            onDismiss = { attachPickerItem = null },
            onSelect = { encodedPt, ptName, add ->
                val result = host.session.attachInventoryItemResult(pendingAttach, encodedPt)
                val verb = if (add) "Added" else "Attached"
                val message = InventoryActionLogic.formatOutfitActionResult(result) {
                    "$verb ${pendingAttach.name} to $ptName."
                }
                if (result.isSuccess) {
                    outfitNotice = message
                } else {
                    error = message
                }
                attachPickerItem = null
            },
        )
    }

    // Bulk Delete to Trash Confirmation Dialog (single confirmation for the whole selection)
    if (confirmBulkDelete && selectedTargets.isNotEmpty() && bulkCaps.canMoveToTrash) {
        val count = selectedTargets.size
        ThemedDialog(
            title = stringResource(R.string.inventory_bulk_delete_title),
            onDismissRequest = { confirmBulkDelete = false },
            modifier = Modifier.testTag("inventory_bulk_delete_dialog"),
            confirmButton = {
                ThemedButton(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmBulkDelete = false
                        val folderIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
                        val itemIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item?.id }
                        runBulkOperation(bulkVerbDeleting, bulkPastTrashed) { onProgress ->
                            host.session.trashInventoryTargetsBulkAsync(
                                folderIds = folderIds,
                                itemIds = itemIds,
                                onProgress = onProgress,
                            )
                        }
                    },
                    modifier = Modifier.testTag("inventory_bulk_delete_confirm"),
                ) { Text(stringResource(R.string.inventory_bulk_delete_confirm)) }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmBulkDelete = false },
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(pluralStringResource(R.plurals.inventory_bulk_delete_body, count, count))
        }
    }

    // Bulk Permanent Delete Confirmation Dialog (single confirmation for the whole selection)
    if (confirmBulkPermanentDelete && selectedTargets.isNotEmpty() && bulkCaps.canDeletePermanently) {
        val count = selectedTargets.size
        ThemedDialog(
            title = stringResource(R.string.inventory_bulk_permanent_delete_title),
            onDismissRequest = { confirmBulkPermanentDelete = false },
            modifier = Modifier.testTag("inventory_bulk_permanent_delete_dialog"),
            confirmButton = {
                ThemedButton(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmBulkPermanentDelete = false
                        val folderIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
                        val itemIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item?.id }
                        runBulkOperation(bulkVerbPurging, bulkPastDeleted) { onProgress ->
                            host.session.deleteInventoryTargetsPermanentlyBulkAsync(
                                folderIds = folderIds,
                                itemIds = itemIds,
                                onProgress = onProgress,
                            )
                        }
                    },
                    modifier = Modifier.testTag("inventory_bulk_permanent_delete_confirm"),
                ) { Text(stringResource(R.string.inventory_bulk_permanent_delete_confirm)) }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmBulkPermanentDelete = false },
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(pluralStringResource(R.plurals.inventory_bulk_permanent_delete_body, count, count))
        }
    }

    // Bulk Move Destination Picker Dialog
    if (showBulkMovePicker && selectedTargets.isNotEmpty() && bulkCaps.canMove) {
        val count = selectedTargets.size
        val candidateFolders = remember(inv, selectedTargets) {
            InventoryActionLogic.eligibleBulkMoveTargets(inv, selectedTargets)
        }
        InventoryDestinationFolderPickerDialog(
            title = pluralStringResource(R.plurals.inventory_bulk_move_title, count, count),
            inv = inv,
            worldInput = host.worldInput,
            candidateFolders = candidateFolders,
            currentParentId = null,
            filterTestTag = "inventory_bulk_move_filter",
            dialogTestTag = "inventory_bulk_move_dialog",
            onSelectFolder = { dest ->
                showBulkMovePicker = false
                val folderIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
                val itemIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item?.id }
                runBulkOperation(bulkVerbMoving, bulkPastMoved) { onProgress ->
                    host.session.moveInventoryTargetsBulkAsync(
                        folderIds = folderIds,
                        itemIds = itemIds,
                        destinationFolderId = dest.id,
                        onProgress = onProgress,
                    )
                }
            },
            onDismiss = { showBulkMovePicker = false },
        )
    }

    // Bulk Share Resident Picker Dialog
    if (showBulkSharePicker && selectedTargets.isNotEmpty() && bulkCaps.canShare) {
        val count = selectedTargets.size
        ResidentPickerDialog(
            target = null,
            requiresNoCopyConfirm = bulkCaps.requiresNoCopyTransferConfirm,
            host = host,
            dialogTitleOverride = pluralStringResource(R.plurals.inventory_bulk_share_title, count, count),
            noCopyNameOverride = pluralStringResource(R.plurals.inventory_bulk_share_nocopy_label, count, count),
            onDismiss = { showBulkSharePicker = false },
            onConfirmShare = { recipientId, recipientName ->
                showBulkSharePicker = false
                val folderIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
                val itemIds = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item?.id }
                runBulkOperation(bulkVerbSharing, bulkPastShared) { onProgress ->
                    host.session.shareInventoryTargetsBulkAsync(
                        folderIds = folderIds,
                        itemIds = itemIds,
                        recipientId = recipientId,
                        recipientName = recipientName,
                        onProgress = onProgress,
                    )
                }
            },
        )
    }
}

@Composable
private fun InventoryBulkActionBar(
    capabilities: InventoryBulkCapabilities,
    busy: Boolean,
    progress: Pair<Int, Int>?,
    progressVerb: String?,
    onMove: () -> Unit,
    onDeleteToTrash: () -> Unit,
    onRestoreFromTrash: () -> Unit,
    onDeletePermanently: () -> Unit,
    onWearOrAdd: () -> Unit,
    onDetach: () -> Unit,
    onShare: () -> Unit,
) {
    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 4.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inventory_bulk_action_bar"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (busy && progress != null && progressVerb != null) {
                LinkpointLoadingState(
                    layout = LinkpointLoadingLayout.Inline,
                    size = 16.dp,
                    label = stringResource(
                        R.string.inventory_bulk_progress,
                        progressVerb,
                        progress.first,
                        progress.second,
                    ),
                )
            } else {
                if (capabilities.hasProtectedSelection) {
                    Text(
                        text = stringResource(R.string.inventory_bulk_protected_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("inventory_bulk_protected_hint"),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedButton(
                        onClick = onMove,
                        enabled = !busy && capabilities.canMove,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_bulk_move"),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.DriveFileMove,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.inventory_bulk_move))
                    }
                    if (capabilities.canRestoreFromTrash) {
                        ThemedButton(
                            onClick = onRestoreFromTrash,
                            enabled = !busy,
                            variant = ThemedButtonVariant.TONAL,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_bulk_restore"),
                        ) {
                            Icon(
                                Icons.Filled.RestoreFromTrash,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.inventory_bulk_restore))
                        }
                    }
                    if (capabilities.canDeletePermanently) {
                        ThemedButton(
                            onClick = onDeletePermanently,
                            enabled = !busy,
                            variant = ThemedButtonVariant.TONAL,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_bulk_delete_permanently"),
                        ) {
                            Icon(
                                Icons.Filled.DeleteForever,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.inventory_bulk_delete_permanently))
                        }
                    } else {
                        ThemedButton(
                            onClick = onDeleteToTrash,
                            enabled = !busy && capabilities.canMoveToTrash,
                            variant = ThemedButtonVariant.TONAL,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_bulk_delete"),
                        ) {
                            Icon(
                                Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.inventory_bulk_delete))
                        }
                    }
                    if (capabilities.canWearOrAdd) {
                        ThemedButton(
                            onClick = onWearOrAdd,
                            enabled = !busy,
                            variant = ThemedButtonVariant.TONAL,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_bulk_wear_add"),
                        ) {
                            Icon(
                                Icons.Filled.Checkroom,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.inventory_bulk_wear_add))
                        }
                    }
                    if (capabilities.canDetach) {
                        ThemedButton(
                            onClick = onDetach,
                            enabled = !busy,
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("inventory_bulk_detach"),
                        ) {
                            Icon(
                                Icons.Filled.RemoveCircleOutline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.inventory_bulk_detach))
                        }
                    }
                    ThemedButton(
                        onClick = onShare,
                        enabled = !busy && capabilities.canShare,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_bulk_share"),
                    ) {
                        Icon(
                            Icons.Filled.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.inventory_bulk_share))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(
    folder: InventoryFolder,
    inv: InventoryState,
    showLocation: Boolean,
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    busy: Boolean = false,
    onOpen: () -> Unit,
    onOpenActions: () -> Unit,
    onToggleSelect: () -> Unit = {},
    onEnterMultiSelect: () -> Unit = {},
) {
    val parentPath = remember(inv, folder.parentId, showLocation) {
        if (!showLocation) null else folder.parentId?.let { inv.folderBreadcrumb(it) }
    }
    SafeListItem(
        headlineContent = { Text(folder.name) },
        supportingContent = if (parentPath != null) {
            { Text(parentPath, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        } else {
            null
        },
        leadingContent = {
            if (isMultiSelectMode) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SkinCheckboxIndicator(checked = isSelected, enabled = !busy)
                    Icon(Icons.Filled.Folder, contentDescription = "Folder")
                }
            } else {
                Icon(Icons.Filled.Folder, contentDescription = "Folder")
            }
        },
        trailingContent = if (isMultiSelectMode) {
            null
        } else {
            {
                ThemedEntityIconButton(
                    icon = Icons.Filled.MoreVert,
                    actionLabel = "Folder actions",
                    entityName = folder.name,
                    enabled = !busy,
                    onClick = onOpenActions,
                )
            }
        },
        containerColor = if (isMultiSelectMode && isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.16f)
        } else {
            Color.Transparent
        },
        modifier = if (isMultiSelectMode) {
            Modifier.toggleable(
                value = isSelected,
                enabled = !busy,
                role = Role.Checkbox,
                onValueChange = { onToggleSelect() },
            )
        } else {
            Modifier.combinedClickable(
                enabled = !busy,
                role = Role.Button,
                onClick = onOpen,
                onLongClick = onEnterMultiSelect,
            )
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(
    item: InventoryItem,
    inv: InventoryState,
    showLocation: Boolean,
    relativeAge: String? = null,
    wornWearable: WornWearable? = null,
    isAttached: Boolean = false,
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    busy: Boolean = false,
    onPrimaryTap: () -> Unit,
    onOpenActions: () -> Unit,
    onToggleSelect: () -> Unit = {},
    onEnterMultiSelect: () -> Unit = {},
) {
    val isWorn = wornWearable != null || isAttached
    val subtitle = remember(item, inv, showLocation, relativeAge, wornWearable, isAttached) {
        if (wornWearable != null) {
            buildString {
                append("Worn · ${wornWearable.wearableType.label} layer")
                if (showLocation) {
                    append(" · ")
                    append(inv.folderBreadcrumb(item.parentId))
                }
                if (relativeAge != null) {
                    append(" · ")
                    append(relativeAge)
                }
            }
        } else if (isAttached) {
            buildString {
                append("Attached · ")
                append(InventoryActionLogic.assetTypeLabel(inv, item))
                if (!item.isLink) {
                    append(" · ")
                    append(item.permissionSummary())
                }
                if (showLocation) {
                    append(" · ")
                    append(inv.folderBreadcrumb(item.parentId))
                }
                if (relativeAge != null) {
                    append(" · ")
                    append(relativeAge)
                }
            }
        } else {
            buildString {
                append(InventoryActionLogic.assetTypeLabel(inv, item))
                inv.resolveWearableType(item)?.let { wt ->
                    append(" · ")
                    append(wt.label)
                }
                if (!item.isLink) {
                    append(" · ")
                    append(item.permissionSummary())
                }
                if (showLocation) {
                    append(" · ")
                    append(inv.folderBreadcrumb(item.parentId))
                }
                if (relativeAge != null) {
                    append(" · ")
                    append(relativeAge)
                }
                if (item.description.isNotBlank()) {
                    append(" · ")
                    append(item.description)
                }
            }
        }
    }
    val effectiveType = remember(inv, item) { inv.effectiveAssetType(item) }
    val leadingIcon = when (effectiveType) {
        InventoryActionLogic.ASSET_LANDMARK -> Icons.Filled.Place

        InventoryActionLogic.ASSET_NOTECARD -> Icons.Filled.Description

        InventoryActionLogic.ASSET_TEXTURE -> Icons.Filled.Image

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
    SafeListItem(
        headlineContent = { Text(item.name) },
        supportingContent = {
            Text(
                text = subtitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = if (isWorn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = if (isMultiSelectMode) {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SkinCheckboxIndicator(checked = isSelected, enabled = !busy)
                    if (leadingIcon != null) {
                        Icon(
                            leadingIcon,
                            contentDescription = null,
                            tint = if (isWorn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else if (leadingIcon != null) {
            {
                Icon(
                    leadingIcon,
                    contentDescription = null,
                    tint = if (isWorn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            null
        },
        trailingContent = if (isMultiSelectMode) {
            null
        } else {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isAttached && wornWearable == null) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
                            modifier = Modifier.testTag("inventory_item_attached_badge"),
                        ) {
                            Text(
                                text = stringResource(R.string.social_info_attached_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                            )
                        }
                    }
                    ThemedEntityIconButton(
                        icon = Icons.Filled.MoreVert,
                        actionLabel = "Item actions",
                        entityName = item.name,
                        enabled = !busy,
                        onClick = onOpenActions,
                    )
                }
            }
        },
        containerColor = if (isMultiSelectMode && isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.16f)
        } else {
            Color.Transparent
        },
        modifier = if (isMultiSelectMode) {
            Modifier.toggleable(
                value = isSelected,
                enabled = !busy,
                role = Role.Checkbox,
                onValueChange = { onToggleSelect() },
            )
        } else {
            Modifier.combinedClickable(
                enabled = !busy,
                role = Role.Button,
                onClick = onPrimaryTap,
                onLongClick = onEnterMultiSelect,
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InventoryActionBottomSheet(
    target: InventoryTarget,
    inv: InventoryState,
    host: ViewerHost,
    onDismiss: () -> Unit,
    onPrimaryLandmarkTeleport: (InventoryItem) -> Unit,
    onPrimaryReadNotecard: (InventoryItem) -> Unit,
    onPreviewTexture: (InventoryItem) -> Unit,
    onEditNotecard: (InventoryItem) -> Unit,
    onNewNotecard: (UUID) -> Unit,
    onWearFolderOutfit: (InventoryFolder, Boolean) -> Unit,
    onOpenAttachmentPicker: (InventoryItem) -> Unit,
    onOutfitNotice: (String) -> Unit,
    onOutfitError: (String) -> Unit,
    onUnpackBox: (InventoryItem) -> Unit,
    onRezItem: (InventoryItem) -> Unit,
    onAddAnimationToAo: (InventoryItem) -> Unit,
    onCreateSubfolder: (UUID) -> Unit,
    onRename: (InventoryTarget) -> Unit,
    onMove: (InventoryTarget) -> Unit,
    onCopy: (InventoryItem) -> Unit,
    onShare: (InventoryTarget) -> Unit,
    onProperties: (InventoryItem) -> Unit,
    onCreateLink: (InventoryItem) -> Unit,
    onRestoreFromTrash: (InventoryTarget) -> Unit,
    onMoveToTrash: (InventoryTarget) -> Unit,
    onDeletePermanentlyRequest: (InventoryTarget) -> Unit,
    onEmptyTrashRequest: () -> Unit,
    onApplySettingsLocally: (InventoryItem) -> Unit = {},
    onApplySettingsToParcelRequest: (InventoryItem) -> Unit = {},
    onOpenSettingsInEepEditor: (InventoryItem) -> Unit = {},
    onUseSharedEnvironment: () -> Unit = {},
) {
    val caps = remember(inv, target) { InventoryActionLogic.capabilitiesFor(inv, target) }
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val activeGestures by host.session.activeGestures.collectAsState()
    val parcel by host.session.parcel.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val envLockedByRlva = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canSetEnvironment()
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val wornHeaderEntry = (target as? InventoryTarget.Item)?.let { t ->
        val targetId = inv.linkTargetId(t.item)
        wornWearables.values.asSequence().flatten().firstOrNull { it.itemId == t.item.id || it.itemId == targetId }
    }
    val isAttachedItem = (target as? InventoryTarget.Item)?.let { t ->
        InventoryActionLogic.isItemAttached(t.item, inv, wornAttachmentIds)
    } ?: false
    val isActiveGesture = (target as? InventoryTarget.Item)?.let { t ->
        val targetId = inv.linkTargetId(t.item)
        inv.effectiveAssetType(t.item) == InventoryActionLogic.ASSET_GESTURE &&
            activeGestures.any { it.itemId == t.item.id || it.itemId == targetId }
    } ?: false
    val headerIcon = when (target) {
        is InventoryTarget.Folder -> Icons.Filled.Folder

        is InventoryTarget.Item -> when (inv.effectiveAssetType(target.item)) {
            InventoryActionLogic.ASSET_TEXTURE -> Icons.Filled.Image

            InventoryActionLogic.ASSET_LANDMARK -> Icons.Filled.Place

            InventoryActionLogic.ASSET_NOTECARD -> Icons.Filled.Description

            InventoryActionLogic.ASSET_ANIMATION,
            InventoryActionLogic.ASSET_GESTURE,
            -> Icons.Filled.Animation

            InventoryActionLogic.ASSET_CLOTHING,
            InventoryActionLogic.ASSET_BODY_PART,
            InventoryActionLogic.ASSET_OBJECT,
            InventoryActionLogic.ASSET_MESH,
            -> Icons.Filled.Checkroom

            InventoryActionLogic.ASSET_SETTINGS -> Icons.Filled.WbSunny

            else -> Icons.Filled.Inventory2
        }
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("inventory_action_bottom_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = null,
                            tint = if (wornHeaderEntry != null || isAttachedItem || isActiveGesture) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = target.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = when (target) {
                        is InventoryTarget.Folder -> {
                            if (caps.isProtectedSystemFolder) {
                                "System folder · ${inv.folderBreadcrumb(target.folder.id)}"
                            } else {
                                "Folder · ${inv.folderBreadcrumb(target.folder.id)}"
                            }
                        }

                        is InventoryTarget.Item -> {
                            val resolvedItem = inv.resolveItem(target.item)
                            val wt = wornHeaderEntry?.wearableType ?: inv.resolveWearableType(target.item)
                            val typeLabel = InventoryActionLogic.assetTypeLabel(inv, target.item)
                            val permLabel = InventoryActionLogic.permissionSummary(resolvedItem)
                            if (wt != null) {
                                "$typeLabel · ${wt.label} · $permLabel"
                            } else {
                                "$typeLabel · $permLabel"
                            }
                        }
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("inventory_sheet_header_meta"),
                    )
                    if (wornHeaderEntry != null) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .testTag("inventory_sheet_worn_badge"),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                                )
                                Text(
                                    text = stringResource(R.string.social_info_currently_worn_on_layer, wornHeaderEntry.wearableType.label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                modifier = Modifier.padding(vertical = 4.dp),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                // Folder shopping & authoring actions
                if (target is InventoryTarget.Folder && caps.canCreateSubfolder) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_wear_add_outfit_items)) },
                        supportingContent = { Text(stringResource(R.string.social_info_attach_wear_clothing_body_parts)) },
                        leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button) { onWearFolderOutfit(target.folder, true) }
                            .testTag("inventory_sheet_wear_folder"),
                    )
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_add_to_outfit)) },
                        supportingContent = { Text(stringResource(R.string.social_info_add_to_outfit_desc)) },
                        leadingContent = { Icon(Icons.Filled.Layers, contentDescription = null) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button) { onWearFolderOutfit(target.folder, false) }
                            .testTag("inventory_sheet_add_folder"),
                    )
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_new_notecard_here)) },
                        leadingContent = { Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button) { onNewNotecard(target.folder.id) }
                            .testTag("inventory_sheet_new_notecard"),
                    )
                }

                // Primary / type-specific item actions
                if (target is InventoryTarget.Item) {
                    val item = target.item
                    val resolved = inv.resolveItem(item)
                    val targetId = inv.linkTargetId(item)
                    when (inv.effectiveAssetType(item)) {
                        InventoryActionLogic.ASSET_TEXTURE -> {
                            SafeListItem(
                                headlineContent = { Text(stringResource(R.string.social_info_preview_texture)) },
                                leadingContent = { Icon(Icons.Filled.Image, contentDescription = null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(role = Role.Button) { onPreviewTexture(resolved) }
                                    .testTag("inventory_sheet_preview_texture"),
                            )
                        }

                        InventoryActionLogic.ASSET_LANDMARK -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_teleport_to_landmark_2)) },
                                    leadingContent = { Icon(Icons.Filled.Place, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onPrimaryLandmarkTeleport(resolved) },
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_NOTECARD -> {
                            SafeListItem(
                                headlineContent = { Text(stringResource(R.string.social_info_read_notecard)) },
                                leadingContent = { Icon(Icons.Filled.Description, contentDescription = null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(role = Role.Button) { onPrimaryReadNotecard(resolved) },
                            )
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_edit_notecard)) },
                                    leadingContent = { Icon(Icons.Filled.EditNote, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onEditNotecard(resolved) }
                                        .testTag("inventory_sheet_edit_notecard"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_OBJECT,
                        InventoryActionLogic.ASSET_MESH,
                        -> {
                            if (caps.canUseItemActions) {
                                val attachFailedMsg = stringResource(R.string.inventory_attach_failed, item.name)
                                SafeListItem(
                                    headlineContent = {
                                        Text(
                                            text = stringResource(R.string.world_inventory_rez_in_world),
                                            modifier = Modifier.testTag("inventory_sheet_rez_in_world"),
                                        )
                                    },
                                    supportingContent = { Text(stringResource(R.string.world_inventory_rez_in_world_desc)) },
                                    leadingContent = { Icon(Icons.Filled.AddBox, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onRezItem(item) }
                                        .testTag("inventory_sheet_rez_item"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_add_stack)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_add_stack_desc)) },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.Layers,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            val res = host.session.attachInventoryItemResult(item, attachmentPt = 0, add = true)
                                            val message = InventoryActionLogic.formatOutfitActionResult(res) { "Added ${item.name}." }
                                            if (res.isSuccess) {
                                                onOutfitNotice(message)
                                            } else {
                                                onOutfitError(message.ifBlank { attachFailedMsg })
                                            }
                                        }
                                        .testTag("inventory_sheet_add_attachment"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_wear_replace)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_wear_replace_desc)) },
                                    leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            val res = host.session.attachInventoryItemResult(item, attachmentPt = 0, add = false)
                                            val message = InventoryActionLogic.formatOutfitActionResult(res) { "Attached ${item.name}." }
                                            if (res.isSuccess) {
                                                onOutfitNotice(message)
                                            } else {
                                                onOutfitError(message.ifBlank { attachFailedMsg })
                                            }
                                        }
                                        .testTag("inventory_sheet_wear_attachment"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_wear_attach)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_choose_attachment_point_mode)) },
                                    leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onOpenAttachmentPicker(item) }
                                        .testTag("inventory_sheet_attach_slot"),
                                )
                            }
                            if (caps.canUseItemActions || isAttachedItem) {
                                SafeListItem(
                                    headlineContent = {
                                        Text(
                                            text = stringResource(R.string.social_info_detach),
                                            color = if (isAttachedItem) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            fontWeight = if (isAttachedItem) FontWeight.Medium else FontWeight.Normal,
                                        )
                                    },
                                    supportingContent = { Text(stringResource(R.string.social_info_detach_desc)) },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.RemoveCircleOutline,
                                            contentDescription = null,
                                            tint = if (isAttachedItem) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    },
                                    containerColor = if (isAttachedItem) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f)
                                    } else {
                                        Color.Transparent
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            val pointName = host.session.resolveAttachmentPointName(targetId).orEmpty()
                                            val res = host.session.detachInventoryItemResult(targetId, pointName)
                                            onOutfitNotice(
                                                InventoryActionLogic.formatOutfitActionResult(res) { "Detached ${item.name}." },
                                            )
                                        }
                                        .testTag("inventory_sheet_detach_item"),
                                )
                            }
                            if (caps.canUseItemActions && inv.effectiveAssetType(item) == InventoryActionLogic.ASSET_OBJECT) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_unpack_box_rez_copy_contents)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_rezzes_box_copies_contents_into)) },
                                    leadingContent = { Icon(Icons.Filled.Unarchive, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onUnpackBox(resolved) }
                                        .testTag("inventory_sheet_unpack_box"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_CLOTHING,
                        InventoryActionLogic.ASSET_BODY_PART,
                        -> {
                            val wornEntry = InventoryActionLogic.findWornWearable(inv, item, wornWearables)
                            val wt = wornEntry?.wearableType ?: inv.resolveWearableType(item)
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = {
                                        Text(if (wt != null) "Wear (Replace ${wt.label})" else "Wear")
                                    },
                                    supportingContent = wt?.let { slot ->
                                        { Text(stringResource(R.string.social_info_updates_wearable_layer_outfit, slot.label)) }
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.Checkroom,
                                            contentDescription = null,
                                            tint = if (wt != null && wt.allowsMultipleLayers) {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            val res = host.session.wearItemResult(item, replace = true)
                                            onOutfitNotice(
                                                InventoryActionLogic.formatOutfitActionResult(res) { "Wearing ${item.name}." },
                                            )
                                        }
                                        .testTag("inventory_sheet_wear_item"),
                                )
                                if (wt == null || wt.isStackable) {
                                    SafeListItem(
                                        headlineContent = { Text(stringResource(R.string.social_info_add_layer)) },
                                        supportingContent = wt?.let { slot ->
                                            { Text(stringResource(R.string.social_info_wear_on_top_of_layers, slot.label)) }
                                        },
                                        leadingContent = { Icon(Icons.Filled.Layers, contentDescription = null) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable(role = Role.Button) {
                                                onDismiss()
                                                val res = host.session.wearItemResult(item, replace = false)
                                                onOutfitNotice(
                                                    InventoryActionLogic.formatOutfitActionResult(res) { "Added ${item.name}." },
                                                )
                                            }
                                            .testTag("inventory_sheet_add_layer"),
                                    )
                                }
                            }
                            if (wornEntry != null) {
                                val isMandatory = wornEntry.isMandatoryBodyPart
                                val takeOffFailedMsg = stringResource(R.string.inventory_takeoff_failed, item.name)
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_take_off)) },
                                    supportingContent = if (isMandatory) {
                                        { Text(stringResource(R.string.social_info_required_body_part_cannot_be)) }
                                    } else {
                                        { Text(stringResource(R.string.social_info_remove_from_layer, wornEntry.wearableType.label)) }
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.RemoveCircleOutline,
                                            contentDescription = null,
                                            tint = if (isMandatory) {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(enabled = !isMandatory, role = Role.Button) {
                                            onDismiss()
                                            val res = host.session.takeOffWearableItemResult(wornEntry.itemId)
                                            val message = InventoryActionLogic.formatOutfitActionResult(res) { "Took off ${item.name}." }
                                            if (res.isSuccess) {
                                                onOutfitNotice(message)
                                            } else {
                                                onOutfitError(message.ifBlank { takeOffFailedMsg })
                                            }
                                        }
                                        .testTag("inventory_sheet_takeoff_item"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_LINK_FOLDER -> {
                            val linkedFolder = inv.resolveLinkedFolderId(item)?.let { inv.folders[it] }
                            if (
                                caps.canUseItemActions &&
                                linkedFolder != null &&
                                InventoryActionLogic.capabilitiesFor(inv, InventoryTarget.Folder(linkedFolder)).canCreateSubfolder
                            ) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_wear_add_outfit_items)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_attach_wear_clothing_body_parts)) },
                                    leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onWearFolderOutfit(linkedFolder, true) }
                                        .testTag("inventory_sheet_wear_folder"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_add_to_outfit)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_add_to_outfit_desc)) },
                                    leadingContent = { Icon(Icons.Filled.Layers, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onWearFolderOutfit(linkedFolder, false) }
                                        .testTag("inventory_sheet_add_folder"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_ANIMATION -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_add_to_client_side_ao)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_assign_to_stand_walk_run)) },
                                    leadingContent = { Icon(Icons.Filled.Animation, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) { onAddAnimationToAo(resolved) }
                                        .testTag("inventory_sheet_add_to_ao"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_GESTURE -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_play_gesture)) },
                                    leadingContent = { Icon(Icons.Filled.Animation, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            runCatching { host.session.playGestureItem(resolved) }
                                                .onFailure { onOutfitNotice(it.message ?: "Not connected to Second Life.") }
                                        },
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_activate_gesture)) },
                                    leadingContent = { Icon(Icons.Filled.AddCircleOutline, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            runCatching { host.session.activateGesture(resolved) }
                                                .onFailure { onOutfitNotice(it.message ?: "Not connected to Second Life.") }
                                        },
                                )
                            }
                            if (caps.canUseItemActions || isActiveGesture) {
                                SafeListItem(
                                    headlineContent = {
                                        Text(
                                            text = stringResource(R.string.social_info_deactivate_gesture),
                                            color = if (isActiveGesture) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            fontWeight = if (isActiveGesture) FontWeight.Medium else FontWeight.Normal,
                                        )
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.RemoveCircleOutline,
                                            contentDescription = null,
                                            tint = if (isActiveGesture) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    },
                                    containerColor = if (isActiveGesture) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f)
                                    } else {
                                        Color.Transparent
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onDismiss()
                                            runCatching { host.session.deactivateGesture(targetId) }
                                                .onFailure { onOutfitNotice(it.message ?: "Not connected to Second Life.") }
                                        }
                                        .testTag("inventory_sheet_deactivate_gesture"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_SETTINGS -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.inventory_settings_apply_local)) },
                                    supportingContent = {
                                        Text(
                                            stringResource(
                                                if (envLockedByRlva) {
                                                    R.string.world_phototools_sky_env_locked_rlva
                                                } else {
                                                    R.string.inventory_settings_apply_local_desc
                                                },
                                            ),
                                        )
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.WbSunny,
                                            contentDescription = null,
                                            tint = if (envLockedByRlva) {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(enabled = !envLockedByRlva, role = Role.Button) {
                                            onApplySettingsLocally(resolved)
                                        }
                                        .testTag("inventory_sheet_settings_apply_local"),
                                )
                                if (parcel != null) {
                                    SafeListItem(
                                        headlineContent = { Text(stringResource(R.string.inventory_settings_apply_parcel)) },
                                        supportingContent = { Text(stringResource(R.string.inventory_settings_apply_parcel_desc)) },
                                        leadingContent = { Icon(Icons.Filled.LocationOn, contentDescription = null) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable(role = Role.Button) {
                                                onApplySettingsToParcelRequest(resolved)
                                            }
                                            .testTag("inventory_sheet_settings_apply_parcel"),
                                    )
                                }
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.inventory_settings_open_eep)) },
                                    supportingContent = { Text(stringResource(R.string.inventory_settings_open_eep_desc)) },
                                    leadingContent = { Icon(Icons.Filled.Tune, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(enabled = !envLockedByRlva, role = Role.Button) {
                                            onOpenSettingsInEepEditor(resolved)
                                        }
                                        .testTag("inventory_sheet_settings_open_eep"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.inventory_settings_use_shared)) },
                                    supportingContent = { Text(stringResource(R.string.inventory_settings_use_shared_desc)) },
                                    leadingContent = { Icon(Icons.Filled.Restore, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clickable(enabled = !envLockedByRlva, role = Role.Button) {
                                            onUseSharedEnvironment()
                                        }
                                        .testTag("inventory_sheet_settings_use_shared"),
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }

                // Share action (enabled for transferable items & user folders; disabled with explanation for non-transferable items)
                if (target is InventoryTarget.Item || caps.canShare) {
                    val shareSubtitle = when {
                        caps.canShare -> stringResource(R.string.inventory_action_share_subtitle)

                        target is InventoryTarget.Item && inv.isItemInTrash(target.item) ->
                            stringResource(R.string.inventory_action_share_disabled_trash)

                        target is InventoryTarget.Item && target.item.isLink ->
                            stringResource(R.string.inventory_action_share_disabled_link)

                        else -> stringResource(R.string.inventory_action_share_disabled_no_transfer)
                    }
                    val shareTint = if (caps.canShare) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    }
                    SafeListItem(
                        headlineContent = {
                            Text(
                                text = stringResource(R.string.inventory_action_share),
                                color = if (caps.canShare) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                },
                            )
                        },
                        supportingContent = {
                            Text(
                                text = shareSubtitle,
                                color = shareTint,
                            )
                        },
                        leadingContent = {
                            Icon(
                                Icons.Filled.PersonAdd,
                                contentDescription = null,
                                tint = shareTint,
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(enabled = caps.canShare, role = Role.Button) { onShare(target) }
                            .testTag("inventory_sheet_share"),
                    )
                }

                if (caps.canViewProperties && target is InventoryTarget.Item) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.inventory_action_properties)) },
                        supportingContent = { Text(stringResource(R.string.inventory_action_properties_subtitle)) },
                        leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button) { onProperties(target.item) }
                            .testTag("inventory_sheet_properties"),
                    )
                }

                if (caps.canCopy && target is InventoryTarget.Item) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_copy_to_folder)) },
                        leadingContent = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                        modifier = Modifier
                            .clickable(role = Role.Button) { onCopy(target.item) }
                            .testTag("inventory_sheet_copy_item"),
                    )
                }

                if (caps.canCreateLink && target is InventoryTarget.Item) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_create_link)) },
                        leadingContent = { Icon(Icons.Filled.Link, contentDescription = null) },
                        modifier = Modifier
                            .clickable(role = Role.Button) { onCreateLink(target.item) }
                            .testTag("inventory_sheet_create_link"),
                    )
                }

                if (caps.canRestoreFromTrash) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_restore_from_trash)) },
                        leadingContent = { Icon(Icons.Filled.RestoreFromTrash, contentDescription = null) },
                        modifier = Modifier
                            .clickable(role = Role.Button) { onRestoreFromTrash(target) }
                            .testTag("inventory_sheet_restore_from_trash"),
                    )
                }

                if (caps.canCreateSubfolder) {
                    val parentForNew = when (target) {
                        is InventoryTarget.Folder -> target.folder.id
                        is InventoryTarget.Item -> target.item.parentId
                    }
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_new_folder)) },
                        leadingContent = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null) },
                        modifier = Modifier.clickable(role = Role.Button) { onCreateSubfolder(parentForNew) },
                    )
                }

                if (caps.canRename) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_rename)) },
                        leadingContent = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        modifier = Modifier.clickable(role = Role.Button) { onRename(target) },
                    )
                }

                if (caps.canMove) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_move_to_folder)) },
                        leadingContent = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                        modifier = Modifier.clickable(role = Role.Button) { onMove(target) },
                    )
                }

                if (caps.canMoveToTrash) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_move_to_trash), color = MaterialTheme.colorScheme.error) },
                        leadingContent = {
                            Icon(
                                Icons.Filled.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        modifier = Modifier.clickable(role = Role.Button) { onMoveToTrash(target) },
                    )
                }

                if (caps.canDeletePermanentlyWithConfirm) {
                    SafeListItem(
                        headlineContent = {
                            Text(stringResource(R.string.social_info_delete_permanently_3), color = MaterialTheme.colorScheme.error)
                        },
                        leadingContent = {
                            Icon(
                                Icons.Filled.DeleteForever,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        modifier = Modifier.clickable(role = Role.Button) { onDeletePermanentlyRequest(target) },
                    )
                }

                if (caps.canEmptyTrashWithConfirm) {
                    SafeListItem(
                        headlineContent = {
                            Text(stringResource(R.string.social_info_empty_trash_3), color = MaterialTheme.colorScheme.error)
                        },
                        leadingContent = {
                            Icon(
                                Icons.Filled.DeleteSweep,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        modifier = Modifier.clickable(role = Role.Button) { onEmptyTrashRequest() },
                    )
                }

                if (caps.isProtectedSystemFolder && !caps.isTrashRootFolder) {
                    Text(
                        text = stringResource(R.string.social_info_protected_system_folders),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryDestinationFolderPickerDialog(
    title: String,
    inv: InventoryState,
    worldInput: WorldInputController,
    candidateFolders: List<InventoryFolder>,
    currentParentId: UUID? = null,
    disableCurrentParent: Boolean = false,
    filterTestTag: String,
    dialogTestTag: String? = null,
    onSelectFolder: (InventoryFolder) -> Unit,
    onDismiss: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    val destinations = remember(inv, candidateFolders, searchQuery) {
        val q = searchQuery.trim()
        candidateFolders.filter { dest ->
            q.isEmpty() ||
                dest.name.contains(q, ignoreCase = true) ||
                inv.folderBreadcrumb(dest.id).contains(q, ignoreCase = true)
        }
    }
    ThemedDialog(
        title = title,
        onDismissRequest = onDismiss,
        modifier = if (dialogTestTag != null) Modifier.testTag(dialogTestTag) else Modifier,
        scrollableBody = false,
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(stringResource(R.string.social_info_filter_destination_folders)) },
                placeholder = { Text(stringResource(R.string.social_info_filter_destination_folders_2)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(worldInput)
                    .testTag(filterTestTag),
            )
            if (destinations.isEmpty()) {
                Text(
                    text = stringResource(R.string.social_info_no_matching_destination_folders),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(destinations, key = { it.id }) { dest ->
                        val isCurrentParent = currentParentId != null && dest.id == currentParentId
                        SafeListItem(
                            headlineContent = {
                                Text(
                                    text = dest.name.ifBlank { "My Inventory" },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = if (isCurrentParent) {
                                        "${inv.folderBreadcrumb(dest.id)} · Current folder"
                                    } else {
                                        inv.folderBreadcrumb(dest.id)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingContent = { Icon(Icons.Filled.Folder, contentDescription = "Folder") },
                            modifier = if (isCurrentParent && disableCurrentParent) {
                                Modifier.fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth().clickable(role = Role.Button) {
                                    onSelectFolder(dest)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

private enum class GroupDetailTab {
    OVERVIEW,
    NOTICES,
    MEMBERS,
    ROLES,
    BANS,
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun GroupsScreen(host: ViewerHost) {
    val groups by host.session.groups.collectAsState()
    val activeSessions by host.session.activeGroupSessions.collectAsState()
    val liveNotices by host.session.groupNotices.collectAsState()
    val activeGroupId by host.session.activeGroupId.collectAsState()
    val profiles by host.session.groupProfiles.collectAsState()
    val titlesMap by host.session.groupTitles.collectAsState()
    val rolesMap by host.session.groupRoles.collectAsState()
    val roleMembersMap by host.session.groupRoleMembers.collectAsState()
    val membersMap by host.session.groupMembers.collectAsState()
    val banListsMap by host.session.groupBanLists.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val noticesMap by host.session.groupNoticeSummaries.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_GROUPS] ?: "groups"
    var selectedGroup by remember { mutableStateOf<GroupInfo?>(null) }
    var rolesGroupId by remember(activeGroupId) { mutableStateOf(activeGroupId) }
    var selectedGroupFilter by remember { mutableStateOf<UUID?>(null) }
    var confirmLeave by remember { mutableStateOf<GroupInfo?>(null) }
    var showPostNoticeFor by remember { mutableStateOf<GroupInfo?>(null) }
    var showInviteFor by remember { mutableStateOf<GroupInfo?>(null) }
    var confirmEject by remember { mutableStateOf<Pair<GroupInfo, GroupMember>?>(null) }
    var ejectError by remember { mutableStateOf<String?>(null) }
    var banActionError by remember { mutableStateOf<String?>(null) }
    var showCreateGroup by remember { mutableStateOf(false) }
    var showEditInfoFor by remember { mutableStateOf<GroupInfo?>(null) }
    var roleEditorState by remember { mutableStateOf<Pair<GroupInfo, GroupRoleData?>?>(null) }
    var confirmDeleteRole by remember { mutableStateOf<Pair<GroupInfo, GroupRoleData>?>(null) }
    var assignRolesTarget by remember { mutableStateOf<Pair<GroupInfo, GroupMember>?>(null) }
    var showAddBanFor by remember { mutableStateOf<GroupInfo?>(null) }
    var confirmBanTarget by remember { mutableStateOf<Triple<GroupInfo, UUID, String>?>(null) }
    val uiScope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    if (groups.isEmpty() && liveNotices.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LinkpointStateBlock(
                message = "The grid has not sent your groups (yet).",
                modifier = Modifier.fillMaxWidth(),
            )
            ThemedButton(
                onClick = { showCreateGroup = true },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_create_button"),
            ) {
                Icon(Icons.Filled.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.group_action_create_group))
            }
        }
        if (showCreateGroup) {
            CreateGroupDialog(host = host, onDismiss = { showCreateGroup = false })
        }
        return
    }

    val filteredLiveNotices = remember(liveNotices, selectedGroupFilter) {
        if (selectedGroupFilter == null) liveNotices else liveNotices.filter { it.groupId == selectedGroupFilter }
    }

    val current = selectedGroup?.let { sel -> groups.firstOrNull { it.id == sel.id } }

    if (activeSubView == "roles") {
        val roleGroup = groups.firstOrNull { it.id == rolesGroupId }
            ?: current
            ?: groups.firstOrNull { it.id == activeGroupId }
            ?: groups.firstOrNull()
        LaunchedEffect(roleGroup?.id) {
            val targetId = roleGroup?.id ?: return@LaunchedEffect
            val _ = runCatching {
                host.session.requestGroupTitles(targetId)
                host.session.requestGroupRoles(targetId)
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("groups_roles_view"),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (groups.size > 1) {
                item(key = "roles_group_picker") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        groups.forEach { g ->
                            ThemedChip(
                                selected = roleGroup?.id == g.id,
                                onClick = { rolesGroupId = g.id },
                                label = { Text(g.name.ifBlank { "—" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            )
                        }
                    }
                }
            }
            if (roleGroup == null) {
                item(key = "roles_empty") {
                    Text(
                        text = stringResource(R.string.group_roles_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                val roleTitles = titlesMap[roleGroup.id].orEmpty()
                val roleList = rolesMap[roleGroup.id].orEmpty()
                val roleProfile = profiles[roleGroup.id]
                item(key = "roles_titles_panel") {
                    val activeTitle = roleTitles.firstOrNull { it.selected }?.title?.ifBlank { null }
                        ?: roleProfile?.memberTitle?.ifBlank { null }
                        ?: stringResource(R.string.group_membership_default_title)
                    ThemedToolPanel(
                        title = "${roleGroup.name.ifBlank { "Group" }} · Active Title",
                        subtitle = activeTitle,
                    ) {
                        if (roleTitles.isEmpty()) {
                            Text(
                                text = stringResource(R.string.group_role_title_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                roleTitles.forEach { roleTitle ->
                                    ThemedHudChip(
                                        label = roleTitle.title.ifBlank { "—" },
                                        icon = Icons.Filled.Badge,
                                        selected = roleTitle.selected,
                                        onClick = {
                                            val _ = runCatching {
                                                host.session.updateGroupTitle(roleGroup.id, roleTitle.roleId)
                                            }
                                        },
                                        modifier = Modifier.testTag("group_roles_title_${roleTitle.roleId}"),
                                    )
                                }
                            }
                        }
                    }
                }
                item(key = "roles_list_header") {
                    ThemedSectionTitle("Group Roles (${roleList.size})")
                }
                if (roleList.isEmpty()) {
                    item(key = "roles_loading") {
                        val fallbackGroupName = stringResource(R.string.group_roles_this_group)
                        Text(
                            text = stringResource(
                                R.string.group_roles_loading_hint,
                                roleGroup.name.ifBlank { fallbackGroupName },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                } else {
                    items(roleList, key = { "role_${it.roleId}" }) { role ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth().testTag("group_role_row_${role.roleId}"),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = role.name.ifBlank { "—" },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = pluralStringResource(
                                            R.plurals.group_role_member_count,
                                            role.memberCount,
                                            role.memberCount,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                if (role.title.isNotBlank()) {
                                    Text(
                                        text = stringResource(R.string.group_role_title_prefix, role.title),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary,
                                    )
                                }
                                if (role.description.isNotBlank()) {
                                    Text(
                                        text = role.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    } else if (current != null) {
        val profile = profiles[current.id]
        val groupTitles = titlesMap[current.id].orEmpty()
        val groupRoles = rolesMap[current.id].orEmpty()
        val membersState = membersMap[current.id] ?: GroupMembersState(groupId = current.id)
        val archivedNotices = noticesMap[current.id].orEmpty()
        val groupLiveNotices = liveNotices.filter { it.groupId == current.id }
        val isActive = current.id == activeGroupId
        val effectivePowers = current.groupPowers or (profile?.powersMask ?: 0L)
        val canSendNotices = GroupPowers.hasPower(effectivePowers, GroupPowers.NOTICES_SEND)
        val canInvite = GroupPowers.hasPower(effectivePowers, GroupPowers.MEMBER_INVITE)
        val canEject = GroupPowers.hasPower(effectivePowers, GroupPowers.MEMBER_EJECT)
        val canBanAccess = GroupPowers.hasPower(effectivePowers, GroupPowers.GROUP_BAN_ACCESS)
        val canChangeIdentity = GroupPowers.hasPower(effectivePowers, GroupPowers.GROUP_CHANGE_IDENTITY)
        val canManageMemberRoles = GroupPowers.hasPower(effectivePowers, GroupPowers.ROLE_ASSIGN_MEMBER) ||
            GroupPowers.hasPower(effectivePowers, GroupPowers.ROLE_REMOVE_MEMBER)
        val ownerRoleId = profile?.ownerRole ?: Messages.NULL_UUID
        val banListState = banListsMap[current.id] ?: GroupBanListState(
            groupId = current.id,
            capAvailable = host.session.hasGroupBanListCap(),
        )
        val unbanFailedMsg = stringResource(R.string.group_unban_failed)
        val activeRoleTitle = groupTitles.firstOrNull { it.selected }?.title?.ifBlank { null }
            ?: profile?.memberTitle?.ifBlank { null }
            ?: stringResource(R.string.group_membership_default_title)
        val totalRolesCount = maxOf(profile?.roleCount ?: 0, groupRoles.size)
        val totalMembersCount = maxOf(profile?.memberCount ?: 0, membersState.totalCount)

        var activeTab by remember(current.id) { mutableStateOf(GroupDetailTab.OVERVIEW) }
        var memberSearch by remember(current.id) { mutableStateOf("") }
        var selectedRoleFilter by remember(current.id) { mutableStateOf<String?>(null) }
        var roleFilterExpanded by remember(current.id) { mutableStateOf(false) }
        var visibleMemberLimit by remember(current.id) { mutableIntStateOf(20) }

        LaunchedEffect(current.id) {
            host.session.markGroupNoticesRead(current.id)
            val _ = runCatching {
                host.session.requestGroupProfile(current.id)
                host.session.requestGroupTitles(current.id)
                host.session.requestGroupNotices(current.id)
            }
        }

        LaunchedEffect(current.id, activeTab) {
            when (activeTab) {
                GroupDetailTab.MEMBERS -> {
                    val _ = runCatching {
                        if (membersState.members.isEmpty() && !membersState.loading) {
                            host.session.requestGroupMembers(current.id)
                        }
                        if (groupRoles.isEmpty()) {
                            host.session.requestGroupRoles(current.id)
                        }
                        if (canManageMemberRoles) {
                            host.session.requestGroupRoleMembers(current.id)
                        }
                    }
                }

                GroupDetailTab.ROLES -> {
                    val _ = runCatching {
                        host.session.requestGroupRoles(current.id)
                        host.session.requestGroupRoleMembers(current.id)
                    }
                }

                GroupDetailTab.BANS -> {
                    if (canBanAccess) {
                        banActionError = null
                        val _ = host.session.fetchGroupBanList(current.id)
                    }
                }

                else -> Unit
            }
        }

        PredictiveBackContentHost(
            enabled = true,
            onBack = { selectedGroup = null },
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainer)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { selectedGroup = null },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.group_back_cd),
                        )
                    }
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = current.name.ifBlank { "—" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subtitleText = if (profile != null) {
                            stringResource(
                                R.string.group_meta_summary,
                                pluralStringResource(R.plurals.group_member_count, profile.memberCount, profile.memberCount),
                                pluralStringResource(R.plurals.group_role_count_badge, profile.roleCount, profile.roleCount),
                                stringResource(
                                    if (profile.openEnrollment) {
                                        R.string.group_enrollment_open
                                    } else {
                                        R.string.group_enrollment_invite_only
                                    },
                                ),
                            )
                        } else {
                            stringResource(R.string.group_fetching_profile)
                        }
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                val groupDetailTabs = remember {
                    listOf(
                        SubViewEntry("overview", "Overview"),
                        SubViewEntry("notices", "Notices"),
                        SubViewEntry("members", "Members"),
                        SubViewEntry("roles", "Roles"),
                        SubViewEntry("bans", "Bans"),
                    )
                }
                ThemedSegmentedSubViewBar(
                    entries = groupDetailTabs,
                    selectedId = activeTab.name.lowercase(),
                    onSelect = { selectedId ->
                        GroupDetailTab.entries
                            .firstOrNull { it.name.equals(selectedId, ignoreCase = true) }
                            ?.let { activeTab = it }
                    },
                    hideOnLcars = false,
                    scrollable = true,
                    labelProvider = { entry ->
                        when (entry.id) {
                            "overview" -> stringResource(R.string.group_tab_overview)
                            "notices" -> stringResource(R.string.group_tab_notices)
                            "members" -> stringResource(R.string.group_tab_members)
                            "roles" -> stringResource(R.string.group_tab_roles)
                            else -> stringResource(R.string.group_tab_bans)
                        }
                    },
                    testTagProvider = { entry ->
                        when (entry.id) {
                            "overview" -> "group_tab_overview"
                            "notices" -> "group_tab_notices"
                            "members" -> "group_tab_members"
                            "roles" -> "group_tab_roles"
                            else -> "group_tab_bans"
                        }
                    },
                )

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (activeTab) {
                        GroupDetailTab.OVERVIEW -> {
                            item(key = "grp_role_card") {
                                GroupActiveRoleCard(
                                    activeRoleTitle = activeRoleTitle,
                                    roleCount = totalRolesCount,
                                    canSendNotices = canSendNotices,
                                    canInvite = canInvite,
                                    onPostNotice = { showPostNoticeFor = current },
                                    onInviteMember = {
                                        val _ = runCatching {
                                            if (groupRoles.isEmpty()) host.session.requestGroupRoles(current.id)
                                        }
                                        showInviteFor = current
                                    },
                                )
                            }

                            item(key = "grp_titles_picker") {
                                ThemedToolPanel(
                                    title = stringResource(R.string.group_role_title_section),
                                    subtitle = activeRoleTitle,
                                ) {
                                    if (groupTitles.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.group_role_title_loading),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    } else {
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            groupTitles.forEach { roleTitle ->
                                                val label = roleTitle.title.ifBlank { "—" }
                                                ThemedHudChip(
                                                    label = label,
                                                    icon = Icons.Filled.Badge,
                                                    selected = roleTitle.selected,
                                                    onClick = {
                                                        val _ = runCatching {
                                                            host.session.updateGroupTitle(current.id, roleTitle.roleId)
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("group_title_${roleTitle.roleId}"),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            item(key = "grp_preferences") {
                                ThemedToolPanel(
                                    title = stringResource(R.string.group_preferences_title),
                                    subtitle = stringResource(R.string.group_preferences_subtitle),
                                ) {
                                    GroupPreferenceToggleRow(
                                        label = stringResource(R.string.group_pref_receive_notices),
                                        description = stringResource(R.string.group_pref_receive_notices_desc),
                                        checked = current.acceptNotices,
                                        onCheckedChange = { enabled ->
                                            val _ = runCatching {
                                                host.session.setGroupAcceptNotices(
                                                    groupId = current.id,
                                                    acceptNotices = enabled,
                                                    listInProfile = current.listInProfile,
                                                )
                                            }
                                        },
                                        modifier = Modifier.testTag("group_toggle_receive_notices"),
                                    )
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                                    GroupPreferenceToggleRow(
                                        label = stringResource(R.string.group_pref_show_in_profile),
                                        description = stringResource(R.string.group_pref_show_in_profile_desc),
                                        checked = current.listInProfile,
                                        onCheckedChange = { visible ->
                                            val _ = runCatching {
                                                host.session.setGroupAcceptNotices(
                                                    groupId = current.id,
                                                    acceptNotices = current.acceptNotices,
                                                    listInProfile = visible,
                                                )
                                            }
                                        },
                                        modifier = Modifier.testTag("group_toggle_show_in_profile"),
                                    )
                                }
                            }

                            if (profile != null && profile.charter.isNotBlank()) {
                                item(key = "grp_charter") {
                                    ThemedToolPanel(title = stringResource(R.string.group_charter_section)) {
                                        Text(profile.charter, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }

                            if (canChangeIdentity) {
                                item(key = "grp_edit_info_cta") {
                                    ThemedButton(
                                        onClick = { showEditInfoFor = current },
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("group_edit_info_button"),
                                    ) {
                                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.group_action_edit_info))
                                    }
                                }
                            }

                            item(key = "grp_leave_section") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    ThemedHudChip(
                                        label = stringResource(R.string.group_action_leave),
                                        icon = Icons.AutoMirrored.Filled.ExitToApp,
                                        accent = cs.error,
                                        onClick = { confirmLeave = current },
                                        modifier = Modifier.testTag("group_leave_button"),
                                    )
                                }
                            }
                        }

                        GroupDetailTab.NOTICES -> {
                            if (canSendNotices) {
                                item(key = "grp_post_notice_cta") {
                                    ThemedButton(
                                        onClick = { showPostNoticeFor = current },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("group_post_notice_button"),
                                    ) {
                                        Icon(Icons.Filled.Campaign, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.group_action_post_notice))
                                    }
                                }
                            }

                            if (groupLiveNotices.isNotEmpty()) {
                                item(key = "grp_live_notice_cards_hdr") {
                                    ThemedSectionTitle("Received Notices (${groupLiveNotices.size})")
                                }
                                items(groupLiveNotices, key = { "detail_notice_${it.id}" }) { notice ->
                                    GroupNoticeCard(notice = notice, host = host, showGroupName = false)
                                }
                            }

                            item(key = "grp_notices_hdr") {
                                ThemedSectionTitle("Group Notices (${archivedNotices.size})")
                            }
                            if (archivedNotices.isEmpty()) {
                                item(key = "grp_no_notices") {
                                    Text(
                                        stringResource(R.string.social_info_no_archived_notices_returned_by),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            } else {
                                items(archivedNotices, key = { it.noticeId }) { n ->
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = cs.surfaceContainerLow,
                                        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable(role = Role.Button) { host.session.requestGroupNoticeBody(n.noticeId) },
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(Icons.Filled.Campaign, contentDescription = null, tint = cs.primary)
                                            Column(Modifier.weight(1f)) {
                                                Text(n.subject.ifBlank { "(No Subject)" }, style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    stringResource(R.string.social_info_by_sender, n.fromName) +
                                                        if (n.hasAttachment) stringResource(R.string.social_info_has_attachment_suffix) else "",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onSurfaceVariant,
                                                )
                                            }
                                            Text(stringResource(R.string.social_info_read), style = MaterialTheme.typography.labelMedium, color = cs.primary)
                                        }
                                    }
                                }
                            }
                        }

                        GroupDetailTab.MEMBERS -> {
                            item(key = "grp_members_role_card") {
                                GroupActiveRoleCard(
                                    activeRoleTitle = activeRoleTitle,
                                    roleCount = totalRolesCount,
                                    canSendNotices = canSendNotices,
                                    canInvite = canInvite,
                                    onPostNotice = { showPostNoticeFor = current },
                                    onInviteMember = { showInviteFor = current },
                                )
                            }

                            item(key = "grp_members_search") {
                                val searchHint = if (totalMembersCount > 0) {
                                    pluralStringResource(R.plurals.group_search_members_hint, totalMembersCount, totalMembersCount)
                                } else {
                                    stringResource(R.string.group_search_members_generic)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ThemedTextField(
                                        value = memberSearch,
                                        onValueChange = { memberSearch = it },
                                        placeholder = { Text(searchHint) },
                                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                        trailingIcon = {
                                            Box {
                                                IconButton(
                                                    onClick = { roleFilterExpanded = true },
                                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Filled.Tune,
                                                        contentDescription = stringResource(R.string.group_filter_roles_cd),
                                                        tint = if (selectedRoleFilter != null) cs.primary else cs.onSurfaceVariant,
                                                    )
                                                }
                                                DropdownMenu(
                                                    expanded = roleFilterExpanded,
                                                    onDismissRequest = { roleFilterExpanded = false },
                                                ) {
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(R.string.group_filter_role_all)) },
                                                        onClick = {
                                                            selectedRoleFilter = null
                                                            roleFilterExpanded = false
                                                        },
                                                    )
                                                    val roleTitles = (
                                                        groupRoles.map { it.title.ifBlank { it.name } } +
                                                            membersState.members.map { it.title }
                                                        ).filter { it.isNotBlank() }.distinct().sorted()
                                                    roleTitles.forEach { roleLabel ->
                                                        DropdownMenuItem(
                                                            text = { Text(roleLabel) },
                                                            onClick = {
                                                                selectedRoleFilter = roleLabel
                                                                roleFilterExpanded = false
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        singleLine = true,
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .weight(1f)
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("group_member_search_input"),
                                    )
                                }
                            }

                            if (ejectError != null) {
                                item(key = "grp_eject_error") {
                                    Text(
                                        text = ejectError.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.error,
                                    )
                                }
                            }

                            val query = memberSearch.trim().lowercase()
                            val filteredMembers = membersState.members.filter { member ->
                                val resolvedName = knownNames[member.agentId].orEmpty()
                                val roleLabel = member.title.ifBlank {
                                    if (member.isOwner) "Owner" else ""
                                }
                                val matchesQuery = query.isEmpty() ||
                                    resolvedName.lowercase().contains(query) ||
                                    roleLabel.lowercase().contains(query) ||
                                    member.agentId.toString().lowercase().contains(query)
                                val matchesRole = selectedRoleFilter == null ||
                                    roleLabel.equals(selectedRoleFilter, ignoreCase = true)
                                matchesQuery && matchesRole
                            }
                            val displayedMembers = filteredMembers.take(visibleMemberLimit)

                            if (membersState.loading && membersState.members.isEmpty()) {
                                item(key = "grp_members_loading") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        LinkpointLoadingState(
                                            layout = LinkpointLoadingLayout.Inline,
                                            size = 20.dp,
                                            label = stringResource(R.string.group_members_loading),
                                        )
                                    }
                                }
                            } else if (filteredMembers.isEmpty()) {
                                item(key = "grp_members_empty") {
                                    Text(
                                        text = stringResource(R.string.group_members_empty),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 8.dp),
                                    )
                                }
                            } else {
                                items(displayedMembers, key = { "member_${it.agentId}" }) { member ->
                                    val resolvedName = knownNames[member.agentId]?.ifBlank { null } ?: "—"
                                    val roleDisplay = member.title.ifBlank {
                                        if (member.isOwner) stringResource(R.string.group_member_owner_badge) else "—"
                                    }
                                    val statusDisplay = member.onlineStatus.ifBlank {
                                        stringResource(R.string.group_member_status_unknown)
                                    }
                                    val canEjectThisMember = canEject && !member.isOwner && member.agentId != host.session.selfId
                                    val canBanThisMember = canBanAccess &&
                                        banListState.capAvailable &&
                                        !member.isOwner &&
                                        member.agentId != host.session.selfId
                                    val canAssignRolesToMember = canManageMemberRoles
                                    GroupMemberCard(
                                        displayName = resolvedName,
                                        subtitle = "$roleDisplay · $statusDisplay",
                                        canAssignRoles = canAssignRolesToMember,
                                        canEject = canEjectThisMember,
                                        canBan = canBanThisMember,
                                        onAssignRoles = {
                                            val _ = runCatching {
                                                if (groupRoles.isEmpty()) host.session.requestGroupRoles(current.id)
                                                host.session.requestGroupRoleMembers(current.id)
                                            }
                                            assignRolesTarget = current to member
                                        },
                                        onEject = { confirmEject = current to member },
                                        onBan = { confirmBanTarget = Triple(current, member.agentId, resolvedName) },
                                    )
                                }

                                val remainingTotal = maxOf(filteredMembers.size, totalMembersCount)
                                if (displayedMembers.size < filteredMembers.size || membersState.loading) {
                                    item(key = "grp_members_load_more") {
                                        ThemedButton(
                                            onClick = { visibleMemberLimit += 20 },
                                            enabled = displayedMembers.size < filteredMembers.size,
                                            variant = ThemedButtonVariant.OUTLINED,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp),
                                        ) {
                                            Text(
                                                stringResource(
                                                    R.string.group_members_load_more,
                                                    displayedMembers.size,
                                                    remainingTotal,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        GroupDetailTab.ROLES -> {
                            groupRolesTabContent(
                                roles = groupRoles,
                                ownerRoleId = ownerRoleId,
                                effectivePowers = effectivePowers,
                                onCreateRole = { roleEditorState = current to null },
                                onEditRole = { role -> roleEditorState = current to role },
                                onDeleteRole = { role -> confirmDeleteRole = current to role },
                            )
                        }

                        GroupDetailTab.BANS -> {
                            groupBansTabContent(
                                banListState = banListState,
                                canBanAccess = canBanAccess,
                                knownNames = knownNames,
                                actionError = banActionError,
                                onRefresh = {
                                    banActionError = null
                                    val _ = uiScope.launch {
                                        val _ = host.session.fetchGroupBanList(current.id)
                                    }
                                },
                                onAddBan = { showAddBanFor = current },
                                onUnban = { entry ->
                                    banActionError = null
                                    val _ = uiScope.launch {
                                        val ok = host.session.unbanGroupMembers(current.id, listOf(entry.agentId))
                                        if (!ok) banActionError = unbanFailedMsg
                                    }
                                },
                            )
                        }
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceContainer)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ThemedButton(
                        onClick = { host.groupTarget.value = current.id to current.name },
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("group_open_chat_${current.id}"),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.group_action_group_chat))
                    }
                    ThemedButton(
                        onClick = { host.session.activateGroup(if (isActive) null else current.id) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("group_activate_tag"),
                    ) {
                        Icon(
                            if (isActive) Icons.AutoMirrored.Filled.LabelOff else Icons.Filled.Badge,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                if (isActive) R.string.group_action_clear_tag else R.string.group_action_activate_tag,
                            ),
                        )
                    }
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("groups_screen"),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (groups.isNotEmpty()) {
                item(key = "groups_hdr") {
                    ThemedToolPanel(
                        title = "Groups (${groups.size})",
                        subtitle = "Tap a group for charter & notices, open group chat, or activate your title tag",
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemedHudChip(
                                label = stringResource(R.string.group_action_create_group),
                                icon = Icons.Filled.AddCircleOutline,
                                onClick = { showCreateGroup = true },
                                modifier = Modifier.testTag("group_create_button"),
                            )
                            if (activeGroupId != null) {
                                ThemedHudChip(
                                    label = "Clear Active Group Tag",
                                    icon = Icons.Filled.Badge,
                                    onClick = { host.session.activateGroup(null) },
                                )
                            }
                        }
                    }
                }
                items(groups, key = { "group_${it.id}" }) { g ->
                    val isTagActive = g.id == activeGroupId
                    val isChatActive = g.id in activeSessions
                    val groupNoticeCount = liveNotices.count { it.groupId == g.id }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isTagActive) cs.primaryContainer.copy(alpha = 0.45f) else cs.surfaceContainerLow,
                        border = BorderStroke(1.dp, if (isTagActive) cs.primary else cs.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button) { selectedGroup = g }
                            .testTag("group_row_${g.id}"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Filled.Groups,
                                contentDescription = null,
                                tint = if (isTagActive) cs.primary else cs.onSurfaceVariant,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    g.name.ifBlank { "—" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (isTagActive) FontWeight.Bold else FontWeight.SemiBold,
                                )
                                val sub = buildString {
                                    if (isTagActive) append("Active Tag · ")
                                    append(if (g.acceptNotices) "Receives group notices" else "Notices off")
                                    if (isChatActive) append(" · Chat active")
                                    if (groupNoticeCount > 0) append(" · $groupNoticeCount notice${if (groupNoticeCount == 1) "" else "s"}")
                                }
                                Text(sub, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            }
                            ThemedHudChip(
                                label = if (isTagActive) "Active" else "Set Tag",
                                checked = isTagActive,
                                onClick = { host.session.activateGroup(if (isTagActive) null else g.id) },
                            )
                            ThemedButton(
                                onClick = { host.groupTarget.value = g.id to g.name },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("group_open_chat_${g.id}"),
                                variant = ThemedButtonVariant.TONAL,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.social_info_chat))
                            }
                        }
                    }
                }
            }

            item(key = "notices_section_header") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.social_info_group_notices_count, liveNotices.size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.primary,
                    )
                    if (groups.size > 1 && liveNotices.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemedChip(
                                selected = selectedGroupFilter == null,
                                onClick = { selectedGroupFilter = null },
                                label = { Text(stringResource(R.string.social_info_all)) },
                            )
                            groups.forEach { g ->
                                val count = liveNotices.count { it.groupId == g.id }
                                if (count > 0 || selectedGroupFilter == g.id) {
                                    ThemedChip(
                                        selected = selectedGroupFilter == g.id,
                                        onClick = { selectedGroupFilter = if (selectedGroupFilter == g.id) null else g.id },
                                        label = { Text("${g.name} ($count)") },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (filteredLiveNotices.isEmpty()) {
                item(key = "notices_empty") {
                    Text(
                        stringResource(R.string.social_info_no_group_notices_received_during),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            } else {
                items(filteredLiveNotices, key = { "notice_${it.id}" }) { notice ->
                    GroupNoticeCard(notice = notice, host = host, showGroupName = true)
                }
            }
        }
    }

    confirmLeave?.let { grp ->
        ThemedDialog(
            title = stringResource(R.string.social_info_leave_group, grp.name),
            onDismissRequest = { confirmLeave = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        host.session.leaveGroup(grp.id)
                        confirmLeave = null
                        selectedGroup = null
                    },
                ) { Text(stringResource(R.string.social_chat_leave)) }
            },
            dismissButton = {
                ThemedButton(onClick = { confirmLeave = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(stringResource(R.string.social_info_you_will_forfeit_your_group))
        }
    }

    showPostNoticeFor?.let { grp ->
        PostGroupNoticeDialog(
            host = host,
            group = grp,
            onDismiss = { showPostNoticeFor = null },
        )
    }

    showInviteFor?.let { grp ->
        InviteGroupMemberDialog(
            host = host,
            group = grp,
            roles = rolesMap[grp.id].orEmpty(),
            onDismiss = { showInviteFor = null },
        )
    }

    confirmEject?.let { (grp, member) ->
        val memberName = knownNames[member.agentId]?.ifBlank { null } ?: member.agentId.toString().take(8)
        val failedCopy = stringResource(R.string.group_eject_failed)
        ThemedDialog(
            title = stringResource(R.string.group_eject_confirm_title, memberName),
            onDismissRequest = { confirmEject = null },
            confirmButton = {
                ThemedButton(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    onClick = {
                        confirmEject = null
                        ejectError = null
                        uiScope.launch {
                            val ok = runCatching {
                                host.session.ejectGroupMember(grp.id, member.agentId)
                            }.getOrDefault(false)
                            if (!ok) {
                                ejectError = failedCopy
                            }
                        }
                    },
                ) { Text(stringResource(R.string.group_eject_confirm_action)) }
            },
            dismissButton = {
                ThemedButton(onClick = { confirmEject = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(stringResource(R.string.group_eject_confirm_body, memberName, grp.name))
        }
    }

    if (showCreateGroup) {
        CreateGroupDialog(
            host = host,
            onDismiss = { showCreateGroup = false },
        )
    }

    showEditInfoFor?.let { grp ->
        EditGroupInfoDialog(
            host = host,
            group = grp,
            profile = profiles[grp.id],
            onDismiss = { showEditInfoFor = null },
        )
    }

    roleEditorState?.let { (grp, existingRole) ->
        val grpProfile = profiles[grp.id]
        val grpPowers = grp.groupPowers or (grpProfile?.powersMask ?: 0L)
        val grpOwnerRole = grpProfile?.ownerRole ?: Messages.NULL_UUID
        RoleEditorDialog(
            host = host,
            groupId = grp.id,
            existingRole = existingRole,
            isOwnersRole = existingRole != null && grpOwnerRole != Messages.NULL_UUID && existingRole.roleId == grpOwnerRole,
            effectivePowers = grpPowers,
            onDismiss = { roleEditorState = null },
        )
    }

    confirmDeleteRole?.let { (grp, role) ->
        val grpOwnerRole = profiles[grp.id]?.ownerRole ?: Messages.NULL_UUID
        DeleteRoleConfirmDialog(
            role = role,
            groupName = grp.name.ifBlank { "—" },
            onConfirm = {
                confirmDeleteRole = null
                val _ = runCatching {
                    val _ = host.session.deleteGroupRole(grp.id, role.roleId, grpOwnerRole)
                }
            },
            onDismiss = { confirmDeleteRole = null },
        )
    }

    assignRolesTarget?.let { (grp, member) ->
        val grpProfile = profiles[grp.id]
        val grpPowers = grp.groupPowers or (grpProfile?.powersMask ?: 0L)
        val grpOwnerRole = grpProfile?.ownerRole ?: Messages.NULL_UUID
        val memberName = knownNames[member.agentId]?.ifBlank { null } ?: member.agentId.toString().take(8)
        val assigned = roleMembersMap[grp.id]?.get(member.agentId).orEmpty()
        AssignMemberRolesDialog(
            member = member,
            memberName = memberName,
            roles = rolesMap[grp.id].orEmpty(),
            initialAssignedRoleIds = assigned,
            ownerRoleId = grpOwnerRole,
            selfId = host.session.selfId ?: Messages.NULL_UUID,
            effectivePowers = grpPowers,
            onSave = { addIds, removeIds ->
                val _ = runCatching {
                    val _ = host.session.updateMemberRoles(
                        groupId = grp.id,
                        memberId = member.agentId,
                        addRoleIds = addIds,
                        removeRoleIds = removeIds,
                        ownerRoleId = grpOwnerRole,
                        targetIsOwner = member.isOwner,
                    )
                }
            },
            onDismiss = { assignRolesTarget = null },
        )
    }

    showAddBanFor?.let { grp ->
        val ownerIds = membersMap[grp.id]?.members?.filter { it.isOwner }?.map { it.agentId }.orEmpty().toSet()
        BanResidentDialog(
            host = host,
            knownNames = knownNames,
            protectedIds = ownerIds + setOfNotNull(host.session.selfId),
            onSelectResident = { targetId, targetName ->
                showAddBanFor = null
                confirmBanTarget = Triple(grp, targetId, targetName)
            },
            onDismiss = { showAddBanFor = null },
        )
    }

    confirmBanTarget?.let { (grp, targetId, targetName) ->
        val banFailedCopy = stringResource(R.string.group_ban_failed)
        val ownerIds = membersMap[grp.id]?.members?.filter { it.isOwner }?.map { it.agentId }.orEmpty().toSet()
        BanConfirmDialog(
            targetName = targetName,
            groupName = grp.name.ifBlank { "—" },
            onConfirm = {
                confirmBanTarget = null
                banActionError = null
                val _ = uiScope.launch {
                    val ok = host.session.banGroupMembers(
                        groupId = grp.id,
                        agentIds = listOf(targetId),
                        protectedOwnerIds = ownerIds,
                    )
                    if (!ok) {
                        banActionError = banFailedCopy
                    }
                }
            },
            onDismiss = { confirmBanTarget = null },
        )
    }
}

@Composable
private fun GroupActiveRoleCard(
    activeRoleTitle: String,
    roleCount: Int,
    canSendNotices: Boolean,
    canInvite: Boolean,
    onPostNotice: () -> Unit,
    onInviteMember: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedCard(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.group_active_role_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = activeRoleTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (roleCount > 0) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainerHigh,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                    ) {
                        Text(
                            text = pluralStringResource(R.plurals.group_role_count_badge, roleCount, roleCount),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            if (canSendNotices || canInvite) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (canSendNotices) {
                        ThemedButton(
                            onClick = onPostNotice,
                            variant = ThemedButtonVariant.TONAL,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("group_card_post_notice"),
                        ) {
                            Icon(Icons.Filled.Campaign, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.group_action_post_notice), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (canInvite) {
                        ThemedButton(
                            onClick = onInviteMember,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("group_card_invite_member"),
                        ) {
                            Icon(Icons.Filled.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.group_action_invite_member), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupPreferenceToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(text = description, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        }
        ThemedSwitch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun GroupMemberCard(
    displayName: String,
    subtitle: String,
    canAssignRoles: Boolean,
    canEject: Boolean,
    canBan: Boolean,
    onAssignRoles: () -> Unit,
    onEject: () -> Unit,
    onBan: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val hasActions = canAssignRoles || canEject || canBan
    val initials = remember(displayName) {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
            parts.size == 1 && parts[0] != "—" -> parts[0].take(2).uppercase()
            else -> "?"
        }
    }
    ThemedCard(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(cs.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSecondaryContainer,
                    fontWeight = FontWeight.Medium,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasActions) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.group_member_actions_cd),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (canAssignRoles) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.group_action_assign_roles)) },
                                onClick = {
                                    menuExpanded = false
                                    onAssignRoles()
                                },
                            )
                        }
                        if (canEject) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.group_action_eject), color = cs.error) },
                                onClick = {
                                    menuExpanded = false
                                    onEject()
                                },
                            )
                        }
                        if (canBan) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.group_action_ban), color = cs.error) },
                                onClick = {
                                    menuExpanded = false
                                    onBan()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PostGroupNoticeDialog(
    host: ViewerHost,
    group: GroupInfo,
    onDismiss: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val attachableItems = remember(inv.items) {
        inv.items.values.flatten().sortedBy { it.name.lowercase() }.take(100)
    }
    var subject by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<InventoryItem?>(null) }
    var pickerExpanded by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val emptySubjectMsg = stringResource(R.string.group_post_notice_empty_subject)
    val cs = MaterialTheme.colorScheme

    ThemedDialog(
        title = stringResource(R.string.group_post_notice_title),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        confirmButton = {
            ThemedButton(
                onClick = {
                    if (subject.trim().isEmpty()) {
                        validationError = emptySubjectMsg
                    } else {
                        val _ = runCatching {
                            host.session.sendGroupNotice(
                                groupId = group.id,
                                subject = subject,
                                body = body,
                                attachment = selectedItem,
                            )
                        }
                        onDismiss()
                    }
                },
            ) { Text(stringResource(R.string.group_post_notice_send)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedTextField(
                value = subject,
                onValueChange = {
                    subject = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.group_post_notice_subject)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput),
            )
            ThemedTextField(
                value = body,
                onValueChange = { body = it },
                label = { Text(stringResource(R.string.group_post_notice_body)) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput),
            )
            Text(
                text = stringResource(R.string.group_post_notice_attachment_label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = selectedItem?.name ?: stringResource(R.string.group_post_notice_attachment_none),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selectedItem != null) {
                    ThemedButton(onClick = { selectedItem = null }, variant = ThemedButtonVariant.TEXT) {
                        Text(stringResource(R.string.group_post_notice_clear_attachment))
                    }
                }
                Box {
                    ThemedButton(
                        onClick = { pickerExpanded = true },
                        enabled = attachableItems.isNotEmpty(),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.group_post_notice_pick_attachment))
                    }
                    DropdownMenu(
                        expanded = pickerExpanded,
                        onDismissRequest = { pickerExpanded = false },
                    ) {
                        attachableItems.forEach { item ->
                            DropdownMenuItem(
                                text = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                onClick = {
                                    selectedItem = item
                                    pickerExpanded = false
                                },
                            )
                        }
                    }
                }
            }
            if (attachableItems.isEmpty()) {
                Text(
                    text = stringResource(R.string.group_post_notice_no_items),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            if (validationError != null) {
                Text(
                    text = validationError.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.error,
                )
            }
        }
    }
}

@Composable
private fun InviteGroupMemberDialog(
    host: ViewerHost,
    group: GroupInfo,
    roles: List<GroupRoleData>,
    onDismiss: () -> Unit,
) {
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val gridSearch by host.session.gridSearch.collectAsState()
    var searchQuery by remember { mutableStateOf("") }
    var selectedInvitee by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var selectedRoleId by remember { mutableStateOf(Messages.NULL_UUID) }
    var roleMenuExpanded by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme

    val candidates = remember(friends, nearby, gridSearch.people, searchQuery) {
        val map = LinkedHashMap<UUID, String>()
        gridSearch.people.forEach { p ->
            val fullName = listOf(p.firstName, p.lastName).filter { it.isNotBlank() }.joinToString(" ")
            if (fullName.isNotBlank()) map[p.agentId] = fullName
        }
        friends.forEach { f ->
            val name = f.name?.ifBlank { null } ?: return@forEach
            map.putIfAbsent(f.id, name)
        }
        nearby.forEach { av ->
            val name = av.name?.ifBlank { null } ?: return@forEach
            map.putIfAbsent(av.id, name)
        }
        val q = searchQuery.trim().lowercase()
        map.entries
            .filter { q.isEmpty() || it.value.lowercase().contains(q) }
            .map { it.key to it.value }
            .take(30)
    }

    val selectedRoleLabel = roles.firstOrNull { it.roleId == selectedRoleId }?.name?.ifBlank { null }
        ?: stringResource(R.string.group_invite_role_everyone)

    ThemedDialog(
        title = stringResource(R.string.group_invite_title),
        onDismissRequest = onDismiss,
        scrollableBody = false,
        confirmButton = {
            ThemedButton(
                enabled = selectedInvitee != null,
                onClick = {
                    val target = selectedInvitee ?: return@ThemedButton
                    val _ = runCatching {
                        host.session.inviteGroupMember(
                            groupId = group.id,
                            inviteeId = target.first,
                            roleId = selectedRoleId,
                        )
                    }
                    onDismiss()
                },
            ) { Text(stringResource(R.string.group_invite_send)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.group_invite_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f).worldTextInputFocus(host.worldInput),
                )
                ThemedButton(
                    onClick = {
                        if (searchQuery.trim().length >= 2) {
                            val _ = runCatching { host.session.searchPeople(searchQuery.trim()) }
                        }
                    },
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.group_invite_search_action))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.group_invite_role_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
                Box {
                    ThemedButton(onClick = { roleMenuExpanded = true }, variant = ThemedButtonVariant.OUTLINED) {
                        Text(selectedRoleLabel)
                    }
                    DropdownMenu(
                        expanded = roleMenuExpanded,
                        onDismissRequest = { roleMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.group_invite_role_everyone)) },
                            onClick = {
                                selectedRoleId = Messages.NULL_UUID
                                roleMenuExpanded = false
                            },
                        )
                        roles.filter { it.roleId != Messages.NULL_UUID }.forEach { role ->
                            DropdownMenuItem(
                                text = { Text(role.name.ifBlank { role.title }) },
                                onClick = {
                                    selectedRoleId = role.roleId
                                    roleMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }

            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.group_invite_candidates_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    candidates.forEach { (id, name) ->
                        val isSelected = selectedInvitee?.first == id
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isSelected) cs.primaryContainer.copy(alpha = 0.5f) else cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, if (isSelected) cs.primary else cs.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { selectedInvitee = id to name },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Interactive card for a received [GroupNotice] (`dialog = 32`), showing title, sender, body,
 * one-tap inventory attachment accept/decline, and `.ics` calendar export.
 */
@Composable
internal fun GroupNoticeCard(
    notice: GroupNotice,
    host: ViewerHost,
    showGroupName: Boolean = true,
) {
    val ctx = LocalContext.current
    val formattedTime = remember(notice.timestampMs) {
        Instant.ofEpochMilli(notice.timestampMs)
            .atZone(ZoneId.systemDefault())
            .format(groupNoticeTimeFmt.withLocale(Locale.getDefault()))
    }
    val isEventLike = remember(notice.subject, notice.body) {
        Ics.looksLikeEventNotice(notice.subject, notice.body)
    }

    ThemedCard(
        modifier = Modifier.fillMaxWidth().testTag("group_notice_card_${notice.id}"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = notice.subject.ifBlank { "Group Notice" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val metaLine = buildString {
                if (showGroupName) {
                    append(notice.groupName.ifBlank { "—" })
                    append(" · ")
                }
                append("From ")
                append(notice.senderName.ifBlank { "—" })
            }
            Text(
                text = metaLine,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
            )

            if (notice.body.isNotBlank()) {
                val sourceLabel = notice.groupName.ifBlank { notice.senderName }.ifBlank { "Group Notice" }
                LinkifiedMessageText(
                    messageId = notice.id,
                    rawText = notice.body,
                    onLinkClick = { uri -> host.handleViewerUri(uri, sourceLabel = sourceLabel) },
                    style = MaterialTheme.typography.bodyMedium,
                    resolveAgentName = { host.session.knownName(it) },
                    resolveGroupName = { gid -> host.session.groups.value.firstOrNull { it.id == gid }?.name },
                )
            }

            if (notice.hasAttachment) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            val itemTitle = notice.attachmentName ?: notice.attachmentTypeLabel ?: "Attachment"
                            val typeTag = notice.attachmentTypeLabel ?: "Item"
                            Text(
                                text = "$itemTitle ($typeTag)",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            when (notice.attachmentState) {
                                NoticeAttachmentState.ACCEPTED -> Text(
                                    stringResource(R.string.social_info_saved_to_inventory),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )

                                NoticeAttachmentState.DECLINED -> Text(
                                    stringResource(R.string.social_info_declined),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )

                                NoticeAttachmentState.AVAILABLE -> Unit
                            }
                        }
                        if (notice.attachmentState == NoticeAttachmentState.AVAILABLE) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ThemedButton(
                                    onClick = { host.session.acceptGroupNoticeAttachment(notice) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("notice_accept_attachment_${notice.id}"),
                                ) {
                                    Text(stringResource(R.string.social_info_save_attachment))
                                }
                                ThemedButton(
                                    onClick = { host.session.declineGroupNoticeAttachment(notice) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("notice_decline_attachment_${notice.id}"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(stringResource(R.string.social_info_decline))
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                val onExportIcs = {
                    val event = Ics.fromGroupNotice(notice, defaultZone = ZoneId.systemDefault())
                    val icsContent = Ics.build(event)
                    shareCalendarIcs(ctx, Ics.fileName(event.summary), icsContent)
                }
                if (isEventLike) {
                    ThemedButton(
                        onClick = onExportIcs,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("notice_export_ics_${notice.id}"),
                        variant = ThemedButtonVariant.TONAL,
                    ) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.social_info_add_event_ics))
                    }
                } else {
                    ThemedButton(
                        onClick = onExportIcs,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("notice_export_ics_${notice.id}"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.social_info_export_ics))
                    }
                }
            }
        }
    }
}

/** Full tabbed resident profile dialog (About, Picks, Classifieds, Notes, IM, Pay L$). */
@Composable
fun ProfileDialog(host: ViewerHost, id: UUID, name: String, onDismiss: () -> Unit) {
    val canContactOther = host.session.selfId != id
    ProfileExtrasDialog(
        host = host,
        id = id,
        name = name,
        loadingLabel = stringResource(R.string.loading_profile),
        onSendIm = if (canContactOther) {
            {
                onDismiss()
                host.imTarget.value = id to name.ifBlank { "—" }
            }
        } else {
            null
        },
        onPayResident = if (canContactOther) {
            {
                onDismiss()
                host.openPaymentModal(PaymentTarget.Resident(id, name.ifBlank { "—" }))
            }
        } else {
            null
        },
        onDismiss = onDismiss,
    )
}

internal fun offerBlockMuteType(offer: PendingOffer): MuteType = when {
    offer is PendingOffer.InventoryOffer && offer.isTaskOffer ->
        if (offer.fromGroup) MuteType.GROUP else MuteType.AGENT

    offer is PendingOffer.GroupInvitation -> MuteType.GROUP

    else -> MuteType.AGENT
}
