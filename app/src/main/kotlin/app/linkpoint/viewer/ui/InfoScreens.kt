package app.linkpoint.viewer.ui

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.LabelOff
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.model.BulkInventoryResult
import app.linkpoint.core.model.ChatUnreadState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupAccountingState
import app.linkpoint.core.model.GroupAccountingSubView
import app.linkpoint.core.model.GroupBanListState
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupContributionResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupMembersState
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.model.GroupParcelsState
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRoleData
import app.linkpoint.core.model.GroupTitle
import app.linkpoint.core.model.InventoryCrawlProgress
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NoticeAttachmentState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.WearableType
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
import app.linkpoint.viewer.UnpackProgressState
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.calendar.CalendarEventDraft
import app.linkpoint.viewer.calendar.EventCalendarIntents
import app.linkpoint.viewer.calendar.EventReminderScheduler
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.calendar.ScheduledEventReminder
import app.linkpoint.viewer.data.GroupChatSilenceState
import app.linkpoint.viewer.data.GroupSilenceDuration
import app.linkpoint.viewer.data.GroupSilenceRule
import app.linkpoint.viewer.data.PersistedGroupSilence
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.EntityActionButtonStyle
import app.linkpoint.viewer.ui.components.LinkifiedMessageText
import app.linkpoint.viewer.ui.components.LinkpointBadge
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.ResponsiveLazyColumn
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedEntityActionButton
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusText
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.audioCombinedClickable
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.audioToggleable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import app.linkpoint.viewer.ui.components.linkpointHeading
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import androidx.compose.foundation.lazy.grid.items as gridItems

private val groupNoticeTimeFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

private val UuidListSaver = listSaver<List<UUID>, String>(
    save = { list -> list.map(UUID::toString) },
    restore = { saved -> saved.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() } },
)

private class InventoryUiState(
    initialLayoutMode: InventoryLayoutMode,
    private val onPersistLayoutMode: (InventoryLayoutMode) -> Unit,
    initialRecentsStripCollapsed: Boolean,
    private val onPersistRecentsStripCollapsed: (Boolean) -> Unit,
    private val getLastFailedRefreshFolderId: () -> UUID?,
    private val setLastFailedRefreshFolderId: (UUID?) -> Unit,
    private val getNotecardEditorMode: () -> NotecardEditMode?,
    private val setNotecardEditorMode: (NotecardEditMode?) -> Unit,
    private val getLinkManagerRequest: () -> LinkManagerLaunchRequest?,
    private val setLinkManagerRequest: (LinkManagerLaunchRequest?) -> Unit,
) {
    private var layoutModeState by mutableStateOf(initialLayoutMode)
    var layoutMode: InventoryLayoutMode
        get() = layoutModeState
        set(value) {
            if (layoutModeState != value) {
                layoutModeState = value
                onPersistLayoutMode(value)
            }
        }

    private var recentsStripCollapsedState by mutableStateOf(initialRecentsStripCollapsed)
    var recentsStripCollapsed: Boolean
        get() = recentsStripCollapsedState
        set(value) {
            if (recentsStripCollapsedState != value) {
                recentsStripCollapsedState = value
                onPersistRecentsStripCollapsed(value)
            }
        }

    var highlightedEntryId by mutableStateOf<UUID?>(null)
    var pendingScrollTarget by mutableStateOf<FindOriginalResolution.Resolved?>(null)
    var baseFilterState by mutableStateOf(InventoryFilterState())
    var recentWindow by mutableStateOf(RecentTimeWindow.LAST_7D)
    var sortOrder by mutableStateOf(InventorySortOrder.NAME_ASC)
    var selectedAssetTypes by mutableStateOf<Set<Int>>(emptySet())
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var inventoryLoadAttempt by mutableIntStateOf(0)
    var forceRefreshNonce by mutableIntStateOf(0)
    var lastHandledRefreshNonce by mutableIntStateOf(0)
    var canRetryInventoryLoad by mutableStateOf(false)
    var lastFailedRefreshFolderId: UUID?
        get() = getLastFailedRefreshFolderId()
        set(value) = setLastFailedRefreshFolderId(value)
    var mutationBusy by mutableStateOf(false)

    // Organization & item action dialogs / sheets
    var activeSheetTarget by mutableStateOf<InventoryTarget?>(null)
    var changeThumbnailTarget by mutableStateOf<InventoryTarget?>(null)
    var sharingTarget by mutableStateOf<InventoryTarget?>(null)
    var propertiesItem by mutableStateOf<InventoryItem?>(null)
    var propertiesFeedback by mutableStateOf<AsyncActionFeedback>(AsyncActionFeedback.Idle)
    var createFolderParentId by mutableStateOf<UUID?>(null)
    var newFolderName by mutableStateOf("")
    var renamingTarget by mutableStateOf<InventoryTarget?>(null)
    var renameText by mutableStateOf("")
    var movingTarget by mutableStateOf<InventoryTarget?>(null)
    var copyingTarget by mutableStateOf<InventoryItem?>(null)
    var linkingTarget by mutableStateOf<InventoryItem?>(null)
    var confirmPermanentDelete by mutableStateOf<InventoryTarget?>(null)
    var confirmEmptyTrash by mutableStateOf(false)
    var confirmEmptyLostAndFound by mutableStateOf(false)

    // Primary tap modals: Landmark teleport confirmation & Notecard UTF-8 reader
    var confirmLandmarkTeleport by mutableStateOf<InventoryItem?>(null)
    var readingNotecard by mutableStateOf<InventoryItem?>(null)
    var notecardBody by mutableStateOf<String?>(null)
    var notecardEmbeddedItemsBlock by mutableStateOf<ByteArray?>(null)
    var notecardEmbeddedItemCount by mutableIntStateOf(0)
    var notecardEmbeddedItems by mutableStateOf<List<NotecardEmbeddedItem>>(emptyList())
    var notecardLoading by mutableStateOf(false)
    var notecardError by mutableStateOf<String?>(null)
    var notecardReloadNonce by mutableIntStateOf(0)
    var editingNotecardItem by mutableStateOf<InventoryItem?>(null)
    var editingNotecardLoading by mutableStateOf(false)
    var editingNotecardError by mutableStateOf<String?>(null)
    var editingNotecardReloadNonce by mutableIntStateOf(0)
    var previewingTexture by mutableStateOf<InventoryItem?>(null)
    var previewingMedia by mutableStateOf<InventoryItem?>(null)
    var editingScript by mutableStateOf<InventoryItem?>(null)
    val editingScriptIsNewState = mutableStateOf(false)
    var editingGestureItem by mutableStateOf<InventoryItem?>(null)
    var notecardEditorMode: NotecardEditMode?
        get() = getNotecardEditorMode()
        set(value) = setNotecardEditorMode(value)
    val createMenuStateHolder = mutableStateOf<InventoryCreateMenuState?>(null)
    var addToAoItem by mutableStateOf<InventoryItem?>(null)
    var attachPickerItem by mutableStateOf<InventoryItem?>(null)
    var outfitNotice by mutableStateOf<String?>(null)
    var showAssetUpload by mutableStateOf(false)

    fun showOutfitNotice(message: String) {
        outfitNotice = message
        error = null
    }

    fun showOutfitError(message: String) {
        error = message
        outfitNotice = null
    }
    var uploadTargetFolderId by mutableStateOf<UUID?>(null)
    var folderActionsMenuExpanded by mutableStateOf(false)
    var showFilterSheet by mutableStateOf(false)
    var linkManagerRequest: LinkManagerLaunchRequest?
        get() = getLinkManagerRequest()
        set(value) = setLinkManagerRequest(value)
    var confirmApplySettingsParcel by mutableStateOf<InventoryItem?>(null)

    // Multi-select & bulk action state
    var selectionState by mutableStateOf(InventorySelectionState())
    var bulkProgress by mutableStateOf<Pair<Int, Int>?>(null)
    var bulkActionVerb by mutableStateOf<String?>(null)
    var confirmBulkDelete by mutableStateOf(false)
    var showBulkMovePicker by mutableStateOf(false)
    var showBulkSharePicker by mutableStateOf(false)
    var confirmBulkPermanentDelete by mutableStateOf(false)
    var bulkFailureDetails by mutableStateOf<List<String>>(emptyList())
    var asyncVisible by mutableStateOf<InventoryVisibleEntries?>(null)
    var lastAsyncQuery by mutableStateOf("")
}

@Composable
private fun rememberInventoryUiState(host: ViewerHost): InventoryUiState {
    val initialLayoutMode = remember(host) {
        InventoryLayoutMode.fromPrefValue(host.prefs.inventoryLayoutMode)
    }
    val initialRecentsStripCollapsed = remember(host) {
        host.prefs.inventoryRecentsStripCollapsed
    }
    var lastFailedRefreshFolderId by remember { mutableStateOf<UUID?>(null) }
    val notecardEditorModeSaver = remember(host) {
        notecardEditModeSaver { itemId -> host.session.inventory.value.findItem(itemId) }
    }
    var notecardEditorMode by rememberSaveable(stateSaver = notecardEditorModeSaver) {
        mutableStateOf<NotecardEditMode?>(null)
    }
    var linkManagerRequest by rememberSaveable(stateSaver = LinkManagerLaunchRequestSaver) {
        mutableStateOf<LinkManagerLaunchRequest?>(null)
    }
    return remember(host) {
        InventoryUiState(
            initialLayoutMode = initialLayoutMode,
            onPersistLayoutMode = { host.prefs.inventoryLayoutMode = it.prefValue },
            initialRecentsStripCollapsed = initialRecentsStripCollapsed,
            onPersistRecentsStripCollapsed = { host.prefs.inventoryRecentsStripCollapsed = it },
            getLastFailedRefreshFolderId = { lastFailedRefreshFolderId },
            setLastFailedRefreshFolderId = { lastFailedRefreshFolderId = it },
            getNotecardEditorMode = { notecardEditorMode },
            setNotecardEditorMode = { notecardEditorMode = it },
            getLinkManagerRequest = { linkManagerRequest },
            setLinkManagerRequest = { linkManagerRequest = it },
        )
    }
}

private fun resolveInventorySubViewTab(activeSubView: String): InventoryTab = when (activeSubView) {
    "recent" -> InventoryTab.RECENT
    "worn" -> InventoryTab.WORN
    "inbox" -> InventoryTab.INBOX
    "library" -> InventoryTab.LIBRARY
    else -> InventoryTab.ALL
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun InventoryScreen(
    host: ViewerHost,
    enableCrossPaneDrag: Boolean = LocalCockpitDragEnabled.current,
) {
    val ctx = LocalContext.current
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val activeOutfitOperationFolderId by host.session.activeOutfitOperationFolderId.collectAsState()
    val isSessionOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val isOutfitMutationBusy = isSessionOutfitMutationBusy || activeOutfitOperationFolderId != null
    val isOutfitSwapBusy = isOutfitMutationBusy
    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val reduceMotion by host.reduceMotionEnabled.collectAsState()
    val pendingReveal by host.pendingInventoryReveal.collectAsState()
    val inventoryClipboard by host.inventoryClipboard.collectAsState()
    val uiScope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    val uiState = rememberInventoryUiState(host)
    val findOriginalNotLoadedMsg = stringResource(R.string.inventory_find_original_not_loaded)
    val findOriginalBrokenMsg = stringResource(R.string.inventory_find_original_broken)
    var path by rememberSaveable(stateSaver = UuidListSaver) { mutableStateOf<List<UUID>>(emptyList()) }
    var libraryPath by rememberSaveable(stateSaver = UuidListSaver) { mutableStateOf<List<UUID>>(emptyList()) }
    var filterQuery by rememberSaveable { mutableStateOf("") }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_INVENTORY] ?: "all"
    val activeTab = resolveInventorySubViewTab(activeSubView)
    val isLibraryTab = activeTab == InventoryTab.LIBRARY
    with(uiState) {
        val pendingLinkManager by host.pendingOpenLinkManager.collectAsState()
        LaunchedEffect(pendingLinkManager) {
            if (pendingLinkManager != null) {
                val consumed = host.consumePendingOpenLinkManager()
                if (consumed != null) {
                    linkManagerRequest = consumed
                }
            }
        }
        val filterState = remember(baseFilterState, activeTab) { baseFilterState.copy(tab = activeTab) }
        val root = inv.rootId
        val libraryRoot = inv.libraryRootId
        val hasActiveSearch = filterQuery.isNotBlank() || selectedAssetTypes.isNotEmpty() || filterState.hasActiveItemFilter || filterState.includeTrash
        fun clearActiveSelection() {
            if (selectionState.hasSelection) {
                selectionState = selectionState.clearSelection()
            }
        }
        LaunchedEffect(activeTab) {
            clearActiveSelection()
            if (activeTab == InventoryTab.LIBRARY && selectionState.isMultiSelectMode) {
                selectionState = selectionState.exitMultiSelect()
            }
            when (activeTab) {
                InventoryTab.RECENT -> sortOrder = InventorySortOrder.NEWEST_FIRST
                InventoryTab.ALL, InventoryTab.LIBRARY -> sortOrder = InventorySortOrder.NAME_ASC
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

        fun applyFindOriginalResolution(resolution: FindOriginalResolution) {
            when (resolution) {
                is FindOriginalResolution.Resolved -> {
                    if (selectionState.isMultiSelectMode) {
                        selectionState = selectionState.exitMultiSelect()
                    }
                    clearSearchAndFilters()
                    if (resolution.isLibrary) {
                        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")
                        libraryPath = resolution.navigationPath
                    } else {
                        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                        path = resolution.navigationPath
                    }
                    sortOrder = InventorySortOrder.NAME_ASC
                    pendingScrollTarget = resolution
                }

                is FindOriginalResolution.NotYetLoaded -> {
                    host.session.startInventoryCrawl()
                    uiScope.launch {
                        snack.currentSnackbarData?.dismiss()
                        val _ = snack.showSnackbar(
                            message = findOriginalNotLoadedMsg,
                            duration = SnackbarDuration.Short,
                        )
                    }
                }

                is FindOriginalResolution.Broken -> {
                    uiScope.launch {
                        snack.currentSnackbarData?.dismiss()
                        val _ = snack.showSnackbar(
                            message = findOriginalBrokenMsg,
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            }
        }

        LaunchedEffect(highlightedEntryId) {
            if (highlightedEntryId != null) {
                delay(2200L)
                highlightedEntryId = null
            }
        }
        val inventoryBackEnabled = !showAssetUpload && (mutationBusy || selectionState.isMultiSelectMode || filterState.tab != InventoryTab.ALL || hasActiveSearch || path.isNotEmpty() || libraryPath.isNotEmpty())
        val handleInventoryBack: () -> Unit = {
            if (!mutationBusy) {
                when {
                    selectionState.isMultiSelectMode -> selectionState = selectionState.exitMultiSelect()

                    hasActiveSearch -> clearSearchAndFilters()

                    isLibraryTab && libraryPath.isNotEmpty() -> {
                        clearActiveSelection()
                        libraryPath = libraryPath.dropLast(1)
                    }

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
                message = stringResource(R.string.world_rlva_inventory_locked_message),
                onEmergencyClear = { host.session.clearRlvaRestrictions() },
                onDisableRlva = { host.setRlvaEnabled(false) },
                modifier = Modifier.testTag("inventory_rlva_locked"),
            )
            return
        }
        if (root == null) {
            ResponsiveScreenContainer(
                modifier = Modifier.fillMaxSize(),
                maxWidth = 840.dp,
                contentModifier = Modifier.testTag("inventory_screen_content"),
            ) {
                LinkpointStateBlock(
                    message = stringResource(R.string.commerce_inv_grid_sent_no_inventory),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            return
        }
        LaunchedEffect(pendingReveal, root) {
            val req = pendingReveal ?: return@LaunchedEffect
            host.consumeInventoryReveal(req.requestId)
            if (showAssetUpload) {
                showAssetUpload = false
                uploadTargetFolderId = null
            }
            val isCrawlComplete = !crawlProgress.isCrawling &&
                inv.unloadedFolderCount == 0 &&
                InventoryActionLogic.unloadedLibraryFolderCount(inv) == 0
            applyFindOriginalResolution(
                InventoryActionLogic.resolveRevealTargetById(
                    state = inv,
                    itemId = req.itemId,
                    isCrawlComplete = isCrawlComplete,
                ),
            )
        }
        if (showAssetUpload) {
            val allTabFolderId = path.lastOrNull() ?: root
            val uploadFolderId = uploadTargetFolderId
                ?: InventoryActionLogic.resolveTabFolderContext(
                    state = inv,
                    tab = filterState.tab,
                    allTabFolderId = allTabFolderId,
                    visible = InventoryVisibleEntries(isGlobalSearch = false, folders = emptyList(), items = emptyList()),
                ).actionFolderId
                ?: allTabFolderId
            AssetUploadScreen(
                host = host,
                initialFolderId = uploadFolderId,
                onClose = {
                    showAssetUpload = false
                    uploadTargetFolderId = null
                },
            )
            return
        }

        val rlvaAllowsShare = remember(rlvaEnabled, rlvaRestrictions) {
            !rlvaEnabled || host.session.rlva.canShareWithAnyResident()
        }
        val selectedTargets = remember(inv, selectionState.selectedIds) {
            InventoryActionLogic.resolveSelectedTargets(inv, selectionState.selectedIds)
        }
        val bulkCaps = remember(inv, selectedTargets, wornWearables, wornAttachmentIds, rlvaAllowsShare) {
            InventoryActionLogic.bulkCapabilitiesFor(
                state = inv,
                targets = selectedTargets,
                wornWearables = wornWearables,
                wornAttachmentIds = wornAttachmentIds,
                rlvaAllowsShare = rlvaAllowsShare,
            )
        }

        fun runBulkOperation(
            verb: String,
            pastTense: String,
            block: suspend (onProgress: (Int, Int) -> Unit) -> BulkInventoryResult,
        ) = launchBulkInventoryOperation(ctx, uiScope, uiState, snack, selectedTargets.size, verb, pastTense, block)

        val activePath = if (isLibraryTab) libraryPath else path
        val libraryMissing = isLibraryTab && libraryRoot == null
        val current: UUID = if (isLibraryTab) {
            libraryRoot?.let { libraryPath.lastOrNull() ?: it } ?: root
        } else {
            path.lastOrNull() ?: root
        }
        val currentFolder = if (libraryMissing) null else inv.folders[current]
        val trashId = inv.trashFolderId()
        val lostAndFoundId = inv.lostAndFoundFolderId()
        val defaultLoadError = stringResource(R.string.inventory_load_failed)

        fun runMutation(actionLabel: String, block: suspend () -> Unit) = launchInventoryMutation(ctx, uiScope, uiState, actionLabel, block)

        fun pasteClipboardIntoFolder(folder: InventoryFolder) = pasteInventoryClipboardIntoFolder(host, ctx, folder, ::runMutation, { outfitNotice = it }, { error = it }) { bulkFailureDetails = it }

        fun pasteClipboardLinkIntoFolder(folder: InventoryFolder) = pasteInventoryClipboardLinkIntoFolder(host, ctx, folder, ::runMutation, { outfitNotice = it }, { error = it }) { bulkFailureDetails = it }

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
        val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
        val defaultLocale = Locale.getDefault()
        val currentFolderItems = if (libraryMissing) null else inv.items[current]
        val browseFolders = remember(inv.folders, current, isBrowseMode, libraryMissing, activeLocaleTags, defaultLocale) {
            if (isBrowseMode && !libraryMissing) {
                InventoryActionLogic.directChildren(inv, current)
            } else {
                emptyList()
            }
        }
        val browseItems = remember(currentFolderItems, sortOrder, isBrowseMode, libraryMissing, activeLocaleTags, defaultLocale) {
            if (isBrowseMode && !libraryMissing) {
                InventoryActionLogic.sortItemsByOrder(currentFolderItems.orEmpty(), sortOrder, locale = defaultLocale)
            } else {
                emptyList()
            }
        }
        val libraryUnloadedFolderCount = remember(inv, isLibraryTab) {
            if (isLibraryTab) InventoryActionLogic.unloadedLibraryFolderCount(inv) else 0
        }
        val visible = if (isBrowseMode) {
            InventoryVisibleEntries(
                isGlobalSearch = false,
                folders = browseFolders,
                items = browseItems,
                isRecentView = false,
                unloadedFolderCount = if (isLibraryTab) {
                    libraryUnloadedFolderCount
                } else if (crawlProgress.totalFolders > 0) {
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
                unloadedFolderCount = if (isLibraryTab) {
                    libraryUnloadedFolderCount
                } else if (crawlProgress.totalFolders > 0) {
                    (crawlProgress.totalFolders - crawlProgress.loadedFolders).coerceAtLeast(0)
                } else {
                    inv.unloadedFolderCount
                },
            )
        }
        val tabContext = remember(inv, filterState.tab, current, visible) {
            InventoryActionLogic.resolveTabFolderContext(
                state = inv,
                tab = filterState.tab,
                allTabFolderId = current,
                visible = visible,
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
        val isLoaded = (
            (filterState.tab != InventoryTab.ALL && filterState.tab != InventoryTab.LIBRARY) ||
                visible.isGlobalSearch ||
                visible.isRecentView ||
                (!libraryMissing && current in inv.loaded)
            ) && !loading && error == null

        fun triggerManualRefresh(folderId: UUID) {
            if (folderId == current) {
                forceRefreshNonce++
                return
            }
            uiScope.launch {
                loading = true
                error = null
                canRetryInventoryLoad = false
                lastFailedRefreshFolderId = null
                try {
                    host.session.fetchInventoryFolder(folderId, force = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.toUserFacingError(ctx, fallbackMessage = defaultLoadError)
                    canRetryInventoryLoad = true
                    lastFailedRefreshFolderId = folderId
                } finally {
                    loading = false
                }
            }
        }

        fun handlePrimaryItemTap(item: InventoryItem) = handleInventoryPrimaryItemTap(
            host = host,
            inv = inv,
            uiState = uiState,
            item = item,
            clearSearchAndFilters = ::clearSearchAndFilters,
            onPathChange = { path = it },
            onLibraryPathChange = { libraryPath = it },
        )

        DisposableEffect(host.worldInput) {
            onDispose {
                host.worldInput.textInputFocused = false
            }
        }

        InventoryLoadingEffects(
            host = host,
            uiState = uiState,
            inv = inv,
            root = root,
            libraryRoot = libraryRoot,
            isLibraryTab = isLibraryTab,
            libraryMissing = libraryMissing,
            path = path,
            libraryPath = libraryPath,
            onPathChange = { path = it },
            onLibraryPathChange = { libraryPath = it },
            filterQuery = filterQuery,
            activePath = activePath,
            current = current,
            filterState = filterState,
            wornWearables = wornWearables,
            wornAttachmentIds = wornAttachmentIds,
            knownNames = knownNames,
            crawlProgress = crawlProgress,
            minCreationDateSec = minCreationDateSec,
            clearActiveSelection = ::clearActiveSelection,
            folders = folders,
            items = items,
            isBrowseMode = isBrowseMode,
            isLoaded = isLoaded,
            reduceMotion = reduceMotion,
            listState = listState,
            gridState = gridState,
            defaultLoadError = defaultLoadError,
        )

        PredictiveBackContentHost(
            enabled = inventoryBackEnabled,
            previewEnabled = !mutationBusy,
            onBack = handleInventoryBack,
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                ResponsiveScreenContainer(
                    modifier = Modifier.fillMaxSize(),
                    maxWidth = 840.dp,
                    contentPadding = PaddingValues(0.dp),
                    contentModifier = Modifier.testTag("inventory_screen_content"),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        InventoryHeaderAndBreadcrumbs(
                            uiState = uiState,
                            inv = inv,
                            crawlProgress = crawlProgress,
                            path = path,
                            libraryPath = libraryPath,
                            onPathChange = { path = it },
                            onLibraryPathChange = { libraryPath = it },
                            filterQuery = filterQuery,
                            isLibraryTab = isLibraryTab,
                            filterState = filterState,
                            hasActiveSearch = hasActiveSearch,
                            clearActiveSelection = ::clearActiveSelection,
                            clearSearchAndFilters = ::clearSearchAndFilters,
                            activePath = activePath,
                            libraryMissing = libraryMissing,
                            current = current,
                            currentFolder = currentFolder,
                            visible = visible,
                            tabContext = tabContext,
                            folders = folders,
                            items = items,
                            totalCount = totalCount,
                            indexedCount = indexedCount,
                            isLoaded = isLoaded,
                            triggerManualRefresh = ::triggerManualRefresh,
                        )
                        InventorySearchAndStatusSection(
                            host = host,
                            ctx = ctx,
                            uiState = uiState,
                            inv = inv,
                            activeOutfitOperationFolderId = activeOutfitOperationFolderId,
                            isOutfitSwapBusy = isOutfitSwapBusy,
                            isConnected = isConnected,
                            crawlProgress = crawlProgress,
                            uiScope = uiScope,
                            filterQuery = filterQuery,
                            onFilterQueryChange = { filterQuery = it },
                            filterState = filterState,
                            clearActiveSelection = ::clearActiveSelection,
                            clearSearchAndFilters = ::clearSearchAndFilters,
                            current = current,
                            visible = visible,
                            tabContext = tabContext,
                            items = items,
                            inventoryClipboard = inventoryClipboard,
                            onPasteClipboard = ::pasteClipboardIntoFolder,
                            onPasteClipboardAsLink = ::pasteClipboardLinkIntoFolder,
                            onClearClipboard = { host.inventoryClipboard.value = emptyList() },
                            triggerManualRefresh = ::triggerManualRefresh,
                        )
                        InventoryQuickRecentsHost(
                            host = host,
                            inv = inv,
                            knownNames = knownNames,
                            tab = filterState.tab,
                            isGlobalSearch = visible.isGlobalSearch,
                            minCreationDateSec = uiState.recentWindow.cutoffEpochSec(nowEpochSec, host.session.loginTimestampSec),
                            collapsed = uiState.recentsStripCollapsed,
                            busy = uiState.mutationBusy,
                            onToggleCollapsed = { uiState.recentsStripCollapsed = !uiState.recentsStripCollapsed },
                            onItemTap = ::handlePrimaryItemTap,
                        )
                        InventoryContentListSection(
                            host = host,
                            uiState = uiState,
                            enableCrossPaneDrag = enableCrossPaneDrag,
                            inv = inv,
                            wornWearables = wornWearables,
                            wornAttachmentIds = wornAttachmentIds,
                            isOutfitMutationBusy = isOutfitMutationBusy,
                            listState = listState,
                            gridState = gridState,
                            path = path,
                            libraryPath = libraryPath,
                            onPathChange = { path = it },
                            onLibraryPathChange = { libraryPath = it },
                            filterQuery = filterQuery,
                            onFilterQueryChange = { filterQuery = it },
                            nowEpochSec = nowEpochSec,
                            isLibraryTab = isLibraryTab,
                            filterState = filterState,
                            libraryRoot = libraryRoot,
                            clearActiveSelection = ::clearActiveSelection,
                            clearSearchAndFilters = ::clearSearchAndFilters,
                            selectedTargets = selectedTargets,
                            bulkCaps = bulkCaps,
                            runBulkOperation = ::runBulkOperation,
                            visible = visible,
                            folders = folders,
                            items = items,
                            handlePrimaryItemTap = ::handlePrimaryItemTap,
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

        InventoryScreenModalsHost(
            host = host,
            ctx = ctx,
            uiState = uiState,
            inv = inv,
            isOutfitSwapBusy = isOutfitSwapBusy,
            crawlProgress = crawlProgress,
            uiScope = uiScope,
            snack = snack,
            filterState = filterState,
            trashId = trashId,
            lostAndFoundId = lostAndFoundId,
            selectedTargets = selectedTargets,
            bulkCaps = bulkCaps,
            clearActiveSelection = ::clearActiveSelection,
            clearSearchAndFilters = ::clearSearchAndFilters,
            applyFindOriginalResolution = ::applyFindOriginalResolution,
            runMutation = ::runMutation,
            onPasteClipboard = ::pasteClipboardIntoFolder,
            onPasteClipboardAsLink = ::pasteClipboardLinkIntoFolder,
            runBulkOperation = ::runBulkOperation,
            folders = folders,
            items = items,
        )
    }
}

private fun launchInventoryMutation(
    ctx: android.content.Context,
    uiScope: CoroutineScope,
    uiState: InventoryUiState,
    actionLabel: String,
    block: suspend () -> Unit,
) {
    with(uiState) {
        uiScope.launch {
            mutationBusy = true
            error = null
            canRetryInventoryLoad = false
            lastFailedRefreshFolderId = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.toUserFacingError(ctx, fallbackMessage = ctx.getString(R.string.social_inventory_action_failed, actionLabel))
            } finally {
                mutationBusy = false
            }
        }
    }
}

private fun handleInventoryPrimaryItemTap(
    host: ViewerHost,
    inv: InventoryState,
    uiState: InventoryUiState,
    item: InventoryItem,
    clearSearchAndFilters: () -> Unit,
    onPathChange: (List<UUID>) -> Unit,
    onLibraryPathChange: (List<UUID>) -> Unit,
) {
    val resolved = inv.resolveItem(item)
    when (InventoryActionLogic.primaryTapDecision(inv, item)) {
        InventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM -> uiState.confirmLandmarkTeleport = resolved

        InventoryPrimaryTapDecision.OPEN_NOTECARD_READER -> {
            uiState.notecardReloadNonce = 0
            uiState.readingNotecard = resolved
        }

        InventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW -> uiState.previewingTexture = resolved

        InventoryPrimaryTapDecision.OPEN_LINKED_FOLDER -> {
            val targetFolderId = inv.resolveLinkedFolderId(item)
            if (targetFolderId != null) {
                clearSearchAndFilters()
                if (inv.isLibraryFolder(targetFolderId)) {
                    host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")
                    onLibraryPathChange(inv.navigationPathTo(targetFolderId))
                } else {
                    host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                    onPathChange(inv.navigationPathTo(targetFolderId))
                }
            } else {
                uiState.activeSheetTarget = InventoryTarget.Item(item)
            }
        }

        InventoryPrimaryTapDecision.OPEN_SCRIPT_EDITOR -> {
            uiState.editingScriptIsNewState.value = false
            uiState.editingScript = item
        }

        InventoryPrimaryTapDecision.OPEN_SOUND_PREVIEW,
        InventoryPrimaryTapDecision.OPEN_ANIMATION_PREVIEW,
        -> uiState.previewingMedia = item

        InventoryPrimaryTapDecision.OPEN_ACTION_SHEET -> uiState.activeSheetTarget = InventoryTarget.Item(item)
    }
}

private fun launchBulkInventoryOperation(
    ctx: android.content.Context,
    uiScope: CoroutineScope,
    uiState: InventoryUiState,
    snack: SnackbarHostState,
    selectedCount: Int,
    verb: String,
    pastTense: String,
    block: suspend (onProgress: (Int, Int) -> Unit) -> BulkInventoryResult,
) {
    with(uiState) {
        uiScope.launch {
            mutationBusy = true
            bulkActionVerb = verb
            bulkProgress = 0 to selectedCount
            bulkFailureDetails = emptyList()
            error = null
            canRetryInventoryLoad = false
            lastFailedRefreshFolderId = null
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
                    bulkFailureDetails = InventoryActionLogic.formatBulkFailureDetails(ctx, result)
                        .filter { it.isNotBlank() }
                        .distinct()
                }
                val summary = InventoryActionLogic.formatBulkActionSummary(
                    actionPastTense = pastTense,
                    succeeded = result.succeeded,
                    failed = result.failed,
                ).asString(ctx)
                snack.currentSnackbarData?.dismiss()
                snack.showSnackbar(
                    message = summary,
                    duration = SnackbarDuration.Short,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.toUserFacingError(ctx, fallbackMessage = ctx.getString(R.string.social_inventory_complete_failed, verb))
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
}

@Composable
private fun InventoryLoadingEffects(
    host: ViewerHost,
    uiState: InventoryUiState,
    inv: InventoryState,
    root: UUID,
    libraryRoot: UUID?,
    isLibraryTab: Boolean,
    libraryMissing: Boolean,
    path: List<UUID>,
    libraryPath: List<UUID>,
    onPathChange: (List<UUID>) -> Unit,
    onLibraryPathChange: (List<UUID>) -> Unit,
    filterQuery: String,
    activePath: List<UUID>,
    current: UUID,
    filterState: InventoryFilterState,
    wornWearables: Map<WearableType, List<WornWearable>>,
    wornAttachmentIds: Set<UUID>,
    knownNames: Map<UUID, String>,
    crawlProgress: InventoryCrawlProgress,
    minCreationDateSec: Int,
    clearActiveSelection: () -> Unit,
    folders: List<InventoryFolder>,
    items: List<InventoryItem>,
    isBrowseMode: Boolean,
    isLoaded: Boolean,
    reduceMotion: Boolean,
    listState: LazyListState,
    gridState: LazyGridState,
    defaultLoadError: String,
) {
    with(uiState) {
        val ctx = LocalContext.current
        // Keep current navigation path valid with full parent ancestry if a folder was moved or deleted.
        LaunchedEffect(inv.folders, path) {
            val reconciled = InventoryActionLogic.reconcileNavigationPath(inv, path)
            if (reconciled != path) {
                onPathChange(reconciled)
            }
        }

        LaunchedEffect(inv.folders, inv.libraryRootId, libraryPath) {
            val reconciled = InventoryActionLogic.reconcileNavigationPath(inv, libraryPath, rootId = inv.libraryRootId)
            if (reconciled != libraryPath) {
                onLibraryPathChange(reconciled)
            }
        }

        // Clear active selections whenever the visible view context changes so hidden off-screen entries are never mutated.
        LaunchedEffect(filterState, path, libraryPath, filterQuery, selectedAssetTypes, recentWindow) {
            clearActiveSelection()
        }

        // Prune deleted or missing IDs from multi-select state whenever inventory updates.
        LaunchedEffect(inv, selectionState.selectedIds) {
            if (selectionState.selectedIds.isNotEmpty()) {
                val pruned = InventoryActionLogic.pruneSelection(selectionState, inv)
                if (pruned != selectionState) {
                    selectionState = pruned
                }
            }
        }

        val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
        val defaultLocale = Locale.getDefault()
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
            knownNames,
            activeLocaleTags,
            defaultLocale,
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
                knownNames = knownNames,
                dispatcher = Dispatchers.Default,
                locale = defaultLocale,
            )
        }

        // Fetch a folder's contents the first time it is opened, when invalidated, or whenever the user taps Refresh.
        LaunchedEffect(current, current in inv.loaded, inventoryLoadAttempt, forceRefreshNonce) {
            if (libraryMissing) {
                loading = false
                error = null
                canRetryInventoryLoad = false
                return@LaunchedEffect
            }
            val isForcedRefresh = forceRefreshNonce != lastHandledRefreshNonce
            if (isForcedRefresh) {
                lastHandledRefreshNonce = forceRefreshNonce
            }
            if (!isForcedRefresh && current in inv.loaded) {
                error = null
                canRetryInventoryLoad = false
                lastFailedRefreshFolderId = null
                return@LaunchedEffect
            }
            loading = true
            error = null
            canRetryInventoryLoad = false
            lastFailedRefreshFolderId = null
            try {
                host.session.fetchInventoryFolder(current, force = isForcedRefresh)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.toUserFacingError(ctx, fallbackMessage = defaultLoadError)
                canRetryInventoryLoad = true
                lastFailedRefreshFolderId = current
            } finally {
                loading = false
            }
        }

        // Fetch notecard asset text whenever a notecard is opened or retried.
        LaunchedEffect(readingNotecard?.id, readingNotecard?.assetId, notecardReloadNonce) {
            val card = readingNotecard ?: return@LaunchedEffect
            notecardLoading = true
            notecardError = null
            notecardBody = null
            notecardEmbeddedItemsBlock = null
            notecardEmbeddedItemCount = 0
            notecardEmbeddedItems = emptyList()
            try {
                val parsed = if (card.parentId == Messages.NULL_UUID) {
                    val assetId = card.assetId
                        ?: throw java.io.IOException(ctx.getString(R.string.social_inventory_notecard_no_asset_id))
                    host.session.fetchNotecardByAssetId(assetId)
                } else {
                    host.session.fetchNotecard(card)
                }
                notecardBody = parsed.bodyText
                notecardEmbeddedItemsBlock = parsed.embeddedItemsBlock
                notecardEmbeddedItemCount = parsed.embeddedItemCount
                notecardEmbeddedItems = parsed.embeddedItems
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notecardError = e.toUserFacingError(ctx, fallbackResId = R.string.social_inventory_notecard_load_failed)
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
                val existing = host.session.fetchNotecard(card)
                editingNotecardItem = null
                notecardEditorMode = NotecardEditMode.Edit(
                    item = card,
                    initialText = existing.bodyText,
                    embeddedItemsBlock = existing.embeddedItemsBlock,
                    embeddedItemCount = existing.embeddedItemCount,
                    embeddedItems = existing.embeddedItems,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                editingNotecardError = e.toUserFacingError(ctx, fallbackResId = R.string.social_inventory_notecard_load_failed)
            } finally {
                editingNotecardLoading = false
            }
        }

        LaunchedEffect(pendingScrollTarget, folders, items, isBrowseMode, isLoaded, current) {
            val target = pendingScrollTarget ?: return@LaunchedEffect
            if (!isBrowseMode) return@LaunchedEffect
            val expectedFolderId = target.navigationPath.lastOrNull()
                ?: if (target.isLibrary) libraryRoot else root
            if (expectedFolderId != current) return@LaunchedEffect
            val scrollIndex = if (target.isFolder) {
                folders.indexOfFirst { it.id == target.targetId }
            } else {
                val itemIdx = items.indexOfFirst { it.id == target.targetId }
                if (itemIdx >= 0) folders.size + itemIdx else -1
            }
            if (scrollIndex >= 0) {
                if (layoutMode == InventoryLayoutMode.GRID) {
                    if (reduceMotion) {
                        gridState.scrollToItem(scrollIndex)
                    } else {
                        gridState.animateScrollToItem(scrollIndex)
                    }
                } else if (reduceMotion) {
                    listState.scrollToItem(scrollIndex)
                } else {
                    listState.animateScrollToItem(scrollIndex)
                }
                highlightedEntryId = target.targetId
                pendingScrollTarget = null
            } else if (isLoaded) {
                pendingScrollTarget = null
            }
        }

        // Pin active navigation path so LRU eviction never drops the visible folder or its breadcrumbs.
        LaunchedEffect(host.session, isLibraryTab, root, libraryRoot, activePath) {
            val activeRoot = if (isLibraryTab) libraryRoot else root
            host.session.setActiveInventoryPath(
                buildList(activePath.size + 1) {
                    if (activeRoot != null) add(activeRoot)
                    addAll(activePath)
                },
            )
        }

        // Start throttled background folder crawl while InventoryScreen is open; stop on dispose.
        DisposableEffect(host.session) {
            host.session.startInventoryCrawl()
            onDispose {
                host.session.stopInventoryCrawl()
                host.session.setActiveInventoryPath(emptyList())
            }
        }

        // Eagerly load Inbox (typeDefault == 50) or Current Outfit (typeDefault == 46) when those tabs are opened or invalidated.
        val eagerTabTargetFolderId = InventoryActionLogic.eagerLoadTargetFolderId(inv, filterState.tab)
        LaunchedEffect(filterState.tab, eagerTabTargetFolderId, eagerTabTargetFolderId != null && eagerTabTargetFolderId in inv.loaded) {
            val targetFolderId = eagerTabTargetFolderId ?: return@LaunchedEffect
            if (targetFolderId in inv.loaded) return@LaunchedEffect
            loading = true
            error = null
            canRetryInventoryLoad = false
            lastFailedRefreshFolderId = null
            try {
                host.session.fetchInventoryFolder(targetFolderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.toUserFacingError(ctx, fallbackMessage = defaultLoadError)
                canRetryInventoryLoad = true
                lastFailedRefreshFolderId = targetFolderId
            } finally {
                loading = false
            }
        }
    }
}

@Composable
private fun InventoryScreenModalsHost(
    host: ViewerHost,
    ctx: android.content.Context,
    uiState: InventoryUiState,
    inv: InventoryState,
    isOutfitSwapBusy: Boolean,
    crawlProgress: InventoryCrawlProgress,
    uiScope: CoroutineScope,
    snack: SnackbarHostState,
    filterState: InventoryFilterState,
    trashId: UUID?,
    lostAndFoundId: UUID?,
    selectedTargets: List<InventoryTarget>,
    bulkCaps: InventoryBulkCapabilities,
    clearActiveSelection: () -> Unit,
    clearSearchAndFilters: () -> Unit,
    applyFindOriginalResolution: (FindOriginalResolution) -> Unit,
    runMutation: (String, suspend () -> Unit) -> Unit,
    onPasteClipboard: (InventoryFolder) -> Unit,
    onPasteClipboardAsLink: (InventoryFolder) -> Unit,
    runBulkOperation: (String, String, suspend ((Int, Int) -> Unit) -> BulkInventoryResult) -> Unit,
    folders: List<InventoryFolder>,
    items: List<InventoryItem>,
) {
    with(uiState) {
        InventoryCreateMenuHost(
            menuState = createMenuStateHolder.value,
            inv = inv,
            onDismiss = { createMenuStateHolder.value = null },
            onNewFolder = { folderId ->
                createMenuStateHolder.value = null
                newFolderName = ""
                createFolderParentId = folderId
            },
            onNewNotecard = { folderId ->
                createMenuStateHolder.value = null
                notecardEditorMode = NotecardEditMode.Create(folderId)
            },
            onNewScript = { folderId ->
                createMenuStateHolder.value = null
                runMutation("create script") {
                    val created = host.session.createScriptAsync(folderId = folderId)
                    editingScriptIsNewState.value = true
                    editingScript = created
                }
            },
            onCreateWearable = { folderId, wearableType ->
                createMenuStateHolder.value = null
                runMutation("create ${wearableType.label}") {
                    val created = host.session.createWearableAsync(
                        wearableType = wearableType,
                        folderId = folderId,
                    )
                    outfitNotice = ctx.getString(R.string.inventory_create_wearable_notice, LocaleFormatters.isolateBidi(created.name))
                }
            },
            onUploadLocalAsset = { folderId ->
                createMenuStateHolder.value = null
                uploadTargetFolderId = folderId
                showAssetUpload = true
            },
        )

        changeThumbnailTarget?.let { target ->
            val sheetTarget = when (target) {
                is InventoryTarget.Folder -> {
                    val latest = inv.folders[target.folder.id] ?: target.folder
                    ChangeThumbnailTarget.GeneralFolder(latest)
                }

                is InventoryTarget.Item -> {
                    val latest = inv.findItem(target.item.id) ?: target.item
                    ChangeThumbnailTarget.Item(latest)
                }
            }
            ChangeThumbnailSheet(
                host = host,
                target = sheetTarget,
                onDismiss = { changeThumbnailTarget = null },
                onStatusMessage = { msg, _ ->
                    uiScope.launch {
                        snack.currentSnackbarData?.dismiss()
                        val _ = snack.showSnackbar(
                            message = msg,
                            duration = SnackbarDuration.Short,
                        )
                    }
                },
            )
        }

        InventoryContextualActionSheetHost(
            host = host,
            ctx = ctx,
            uiState = uiState,
            inv = inv,
            isOutfitSwapBusy = isOutfitSwapBusy,
            crawlProgress = crawlProgress,
            uiScope = uiScope,
            filterState = filterState,
            clearActiveSelection = clearActiveSelection,
            clearSearchAndFilters = clearSearchAndFilters,
            applyFindOriginalResolution = applyFindOriginalResolution,
            runMutation = runMutation,
            onPasteClipboard = onPasteClipboard,
            onPasteClipboardAsLink = onPasteClipboardAsLink,
            folders = folders,
            items = items,
        )
        linkManagerRequest?.let { req ->
            InventoryLinkManagerSheet(
                host = host,
                request = req,
                onJumpToLink = { linkItem ->
                    val isLibrary = inv.isLibraryItem(linkItem) || inv.isLibraryFolder(linkItem.parentId)
                    applyFindOriginalResolution(
                        FindOriginalResolution.Resolved(
                            targetId = linkItem.id,
                            isFolder = false,
                            isLibrary = isLibrary,
                            navigationPath = inv.navigationPathTo(linkItem.parentId),
                        ),
                    )
                },
                onDismiss = { linkManagerRequest = null },
            )
        }
        InventoryOrganizeDialogsHost(
            host = host,
            ctx = ctx,
            uiState = uiState,
            inv = inv,
            uiScope = uiScope,
            trashId = trashId,
            lostAndFoundId = lostAndFoundId,
            runMutation = runMutation,
            folders = folders,
        )
        InventoryPreviewAndEditorModalsHost(
            host = host,
            ctx = ctx,
            uiState = uiState,
            inv = inv,
            items = items,
        )
        InventoryBulkActionDialogsHost(
            host = host,
            ctx = ctx,
            uiState = uiState,
            inv = inv,
            selectedTargets = selectedTargets,
            bulkCaps = bulkCaps,
            runBulkOperation = runBulkOperation,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun InventoryHeaderAndBreadcrumbs(
    uiState: InventoryUiState,
    inv: InventoryState,
    crawlProgress: InventoryCrawlProgress,
    path: List<UUID>,
    libraryPath: List<UUID>,
    onPathChange: (List<UUID>) -> Unit,
    onLibraryPathChange: (List<UUID>) -> Unit,
    filterQuery: String,
    isLibraryTab: Boolean,
    filterState: InventoryFilterState,
    hasActiveSearch: Boolean,
    clearActiveSelection: () -> Unit,
    clearSearchAndFilters: () -> Unit,
    activePath: List<UUID>,
    libraryMissing: Boolean,
    current: UUID,
    currentFolder: InventoryFolder?,
    visible: InventoryVisibleEntries,
    tabContext: InventoryTabFolderContext,
    folders: List<InventoryFolder>,
    items: List<InventoryItem>,
    totalCount: Int,
    indexedCount: Int,
    isLoaded: Boolean,
    triggerManualRefresh: (UUID) -> Unit,
) {
    with(uiState) {
        if (selectionState.isMultiSelectMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 2.dp)
                    .testTag("inventory_multi_select_toolbar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedIconButton(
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
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 2.dp),
            ) {
                val isCompactHeader = maxWidth < 460.dp
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasActiveSearch || ((filterState.tab == InventoryTab.ALL || filterState.tab == InventoryTab.LIBRARY) && activePath.isNotEmpty())) {
                            ThemedIconButton(
                                onClick = {
                                    if (hasActiveSearch) {
                                        clearSearchAndFilters()
                                    } else if (isLibraryTab) {
                                        clearActiveSelection()
                                        onLibraryPathChange(libraryPath.dropLast(1))
                                    } else {
                                        clearActiveSelection()
                                        onPathChange(path.dropLast(1))
                                    }
                                },
                                enabled = !mutationBusy,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = if (hasActiveSearch) {
                                        stringResource(R.string.inventory_share_clear_search_cd)
                                    } else {
                                        stringResource(R.string.world_world_up)
                                    },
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
                                    visible.isRecentView -> stringResource(R.string.social_info_recent_items)

                                    filterState.tab == InventoryTab.LIBRARY && !visible.isGlobalSearch ->
                                        currentFolder?.name ?: stringResource(R.string.inventory_section_library)

                                    filterState.tab == InventoryTab.ALL && !visible.isGlobalSearch && path.isNotEmpty() ->
                                        currentFolder?.name ?: stringResource(R.string.social_info_inventory_title)

                                    visible.isGlobalSearch && filterQuery.isNotBlank() ->
                                        stringResource(R.string.social_info_search_results)

                                    else -> stringResource(R.string.social_info_inventory_title)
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
                            } else if (!isLibraryTab && crawlProgress.isCrawling && crawlProgress.totalFolders > 0) {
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
                                val countAnnouncement = if (isLibraryTab) {
                                    baseCount
                                } else if (filterState.tab == InventoryTab.ALL && !visible.isGlobalSearch) {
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
                        if (!isCompactHeader) {
                            InventoryHeaderToolbarActions(
                                uiState = uiState,
                                isLibraryTab = isLibraryTab,
                                tabContext = tabContext,
                                folders = folders,
                                items = items,
                                triggerManualRefresh = triggerManualRefresh,
                            )
                        }
                    }
                    if (isCompactHeader) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InventoryHeaderToolbarActions(
                                uiState = uiState,
                                isLibraryTab = isLibraryTab,
                                tabContext = tabContext,
                                folders = folders,
                                items = items,
                                triggerManualRefresh = triggerManualRefresh,
                            )
                        }
                    }
                }
            }
        }
        val breadcrumbFolders = remember(inv, current, libraryMissing) {
            if (libraryMissing) emptyList() else inv.folderBreadcrumbFolders(current)
        }
        if ((filterState.tab == InventoryTab.ALL || filterState.tab == InventoryTab.LIBRARY) && breadcrumbFolders.isNotEmpty()) {
            val breadcrumbScroll = rememberScrollState()
            LaunchedEffect(current, breadcrumbFolders.size) {
                breadcrumbScroll.animateScrollTo(breadcrumbScroll.maxValue)
            }
            val breadcrumbText = remember(inv, current, libraryMissing) {
                if (libraryMissing) "" else inv.folderBreadcrumb(current)
            }
            val breadcrumbCd = stringResource(R.string.social_info_current_folder_path_cd, breadcrumbText)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(breadcrumbScroll)
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .semantics { contentDescription = breadcrumbCd }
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
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = folder.name.ifBlank {
                            stringResource(
                                if (isLibraryTab) {
                                    R.string.inventory_section_library
                                } else {
                                    R.string.social_info_my_inventory
                                },
                            )
                        },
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
                            .themedEnabledState(!mutationBusy)
                            .audioClickable(enabled = !mutationBusy, role = Role.Button) {
                                clearActiveSelection()
                                if (hasActiveSearch) {
                                    clearSearchAndFilters()
                                }
                                if (isLibraryTab) {
                                    onLibraryPathChange(inv.navigationPathTo(folder.id))
                                } else {
                                    onPathChange(inv.navigationPathTo(folder.id))
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                            .testTag("inventory_breadcrumb_${folder.id}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryHeaderToolbarActions(
    uiState: InventoryUiState,
    isLibraryTab: Boolean,
    tabContext: InventoryTabFolderContext,
    folders: List<InventoryFolder>,
    items: List<InventoryItem>,
    triggerManualRefresh: (UUID) -> Unit,
) {
    with(uiState) {
        if (!isLibraryTab) {
            ThemedIconButton(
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
        }
        val isGridMode = layoutMode == InventoryLayoutMode.GRID
        ThemedIconButton(
            onClick = {
                layoutMode = if (isGridMode) {
                    InventoryLayoutMode.LIST
                } else {
                    InventoryLayoutMode.GRID
                }
            },
            enabled = !mutationBusy,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("inventory_layout_mode_toggle"),
        ) {
            Icon(
                imageVector = if (isGridMode) {
                    Icons.AutoMirrored.Filled.ViewList
                } else {
                    Icons.Filled.GridView
                },
                contentDescription = stringResource(
                    if (isGridMode) {
                        R.string.inventory_layout_switch_to_list
                    } else {
                        R.string.inventory_layout_switch_to_grid
                    },
                ),
            )
        }
        val manualRefreshFolderId = tabContext.manualRefreshFolderId
        if (tabContext.canEmptyLostAndFound) {
            ThemedIconButton(
                onClick = { confirmEmptyLostAndFound = true },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("inventory_empty_lost_and_found"),
            ) {
                Icon(
                    Icons.Filled.DeleteSweep,
                    contentDescription = stringResource(R.string.social_info_empty_lost_and_found_2),
                )
            }
        }
        if (tabContext.canEmptyTrash) {
            ThemedIconButton(
                onClick = { confirmEmptyTrash = true },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("inventory_empty_trash"),
            ) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = stringResource(R.string.social_info_empty_trash_2))
            }
            ThemedIconButton(
                onClick = {
                    if (manualRefreshFolderId != null) {
                        triggerManualRefresh(manualRefreshFolderId)
                    }
                },
                enabled = !loading && !mutationBusy && manualRefreshFolderId != null,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("inventory_refresh"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.commerce_linden_payment_modal_refresh))
            }
        } else if (tabContext.canCreateInFolder) {
            val actionFolderId = tabContext.actionFolderId
            if (actionFolderId != null) {
                ThemedIconButton(
                    onClick = {
                        newFolderName = ""
                        createFolderParentId = actionFolderId
                    },
                    enabled = !mutationBusy,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_toolbar_new_folder"),
                ) {
                    Icon(
                        Icons.Filled.CreateNewFolder,
                        contentDescription = stringResource(R.string.social_info_new_folder),
                    )
                }
                ThemedIconButton(
                    onClick = {
                        createMenuStateHolder.value = InventoryCreateMenuState(
                            folderId = actionFolderId,
                            initialPage = InventoryCreateMenuPage.ROOT,
                        )
                    },
                    enabled = !mutationBusy,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_create_menu"),
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.inventory_create_menu),
                    )
                }
                Box {
                    ThemedIconButton(
                        onClick = { folderActionsMenuExpanded = true },
                        enabled = !mutationBusy,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_folder_actions_menu"),
                    ) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.inventory_preview_more_actions),
                        )
                    }
                    ThemedDropdownMenu(
                        expanded = folderActionsMenuExpanded,
                        onDismissRequest = { folderActionsMenuExpanded = false },
                    ) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.social_info_new_folder)) },
                            leadingIcon = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                folderActionsMenuExpanded = false
                                newFolderName = ""
                                createFolderParentId = actionFolderId
                            },
                            modifier = Modifier.testTag("inventory_new_folder"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.inventory_action_new_notecard)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null) },
                            onClick = {
                                folderActionsMenuExpanded = false
                                notecardEditorMode = NotecardEditMode.Create(actionFolderId)
                            },
                            modifier = Modifier.testTag("inventory_new_notecard"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.inventory_action_upload_local_asset)) },
                            leadingIcon = { Icon(Icons.Filled.CloudUpload, contentDescription = null) },
                            onClick = {
                                folderActionsMenuExpanded = false
                                uploadTargetFolderId = actionFolderId
                                showAssetUpload = true
                            },
                            modifier = Modifier.testTag("inventory_upload_asset"),
                        )
                        HorizontalDivider()
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.inventory_action_cleanup_broken_links)) },
                            leadingIcon = { Icon(Icons.Filled.LinkOff, contentDescription = null) },
                            onClick = {
                                folderActionsMenuExpanded = false
                                linkManagerRequest = LinkManagerLaunchRequest(
                                    initialTab = LinkManagerTab.BROKEN_LINKS,
                                    source = null,
                                )
                            },
                            modifier = Modifier.testTag("inventory_menu_broken_links"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.commerce_linden_payment_modal_refresh)) },
                            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                            enabled = !loading && !mutationBusy && manualRefreshFolderId != null,
                            onClick = {
                                folderActionsMenuExpanded = false
                                if (manualRefreshFolderId != null) {
                                    triggerManualRefresh(manualRefreshFolderId)
                                }
                            },
                            modifier = Modifier.testTag("inventory_refresh"),
                        )
                    }
                }
            } else {
                ThemedIconButton(
                    onClick = {
                        if (manualRefreshFolderId != null) {
                            triggerManualRefresh(manualRefreshFolderId)
                        }
                    },
                    enabled = !loading && !mutationBusy && manualRefreshFolderId != null,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("inventory_refresh"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.commerce_linden_payment_modal_refresh))
                }
            }
        } else {
            ThemedIconButton(
                onClick = {
                    if (manualRefreshFolderId != null) {
                        triggerManualRefresh(manualRefreshFolderId)
                    }
                },
                enabled = !loading && !mutationBusy && manualRefreshFolderId != null,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("inventory_refresh"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.commerce_linden_payment_modal_refresh))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun InventorySearchAndStatusSection(
    host: ViewerHost,
    ctx: android.content.Context,
    uiState: InventoryUiState,
    inv: InventoryState,
    activeOutfitOperationFolderId: UUID?,
    isOutfitSwapBusy: Boolean,
    isConnected: Boolean,
    crawlProgress: InventoryCrawlProgress,
    uiScope: CoroutineScope,
    filterQuery: String,
    onFilterQueryChange: (String) -> Unit,
    filterState: InventoryFilterState,
    clearActiveSelection: () -> Unit,
    clearSearchAndFilters: () -> Unit,
    current: UUID,
    visible: InventoryVisibleEntries,
    tabContext: InventoryTabFolderContext,
    items: List<InventoryItem>,
    inventoryClipboard: List<InventoryClipboardItem>,
    onPasteClipboard: (InventoryFolder) -> Unit,
    onPasteClipboardAsLink: (InventoryFolder) -> Unit,
    onClearClipboard: () -> Unit,
    triggerManualRefresh: (UUID) -> Unit,
) {
    with(uiState) {
        ThemedTextField(
            value = filterQuery,
            onValueChange = {
                clearActiveSelection()
                onFilterQueryChange(it)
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
                    ThemedIconButton(
                        onClick = { clearSearchAndFilters() },
                        enabled = !mutationBusy,
                    ) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.inventory_share_clear_search_cd))
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .worldTextInputFocus(host.worldInput)
                .testTag("inventory_search_input"),
        )
        // Compact utility row: Time window chips (in Recent mode) + Sort toggle + badged Filters + Clear
        val chipFilterSelection = remember(filterState, selectedAssetTypes) {
            InventoryChipFilterSelection(filterState = filterState, selectedAssetTypes = selectedAssetTypes)
        }
        val activeFilterCount = chipFilterSelection.activeFilterCount
        val filtersLabel = stringResource(R.string.commerce_grid_search_filters)
        val filtersBadgeAnnouncement = if (activeFilterCount > 0) {
            pluralStringResource(R.plurals.inventory_filters_active_cd, activeFilterCount, activeFilterCount)
        } else {
            filtersLabel
        }
        ThemedFlowActionRow(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 2.dp)
                .testTag("inventory_utility_row"),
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
                        label = { Text(stringResource(window.labelRes), maxLines = 1) },
                        shape = LocalLinkpointLook.current.badgeShape,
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
                shape = LocalLinkpointLook.current.badgeShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("inventory_sort_toggle"),
            )
            ThemedChip(
                selected = activeFilterCount > 0,
                enabled = !mutationBusy,
                onClick = { showFilterSheet = true },
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Text(text = filtersLabel, maxLines = 1)
                        if (activeFilterCount > 0) {
                            LinkpointBadge(
                                count = activeFilterCount,
                                contentDescription = filtersBadgeAnnouncement,
                                tag = "inventory_filters_badge",
                            )
                        }
                    }
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                shape = LocalLinkpointLook.current.badgeShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = filtersBadgeAnnouncement
                    }
                    .testTag("inventory_filters_button"),
            )
            if (activeFilterCount > 0) {
                ThemedChip(
                    selected = false,
                    enabled = !mutationBusy,
                    onClick = { clearSearchAndFilters() },
                    label = { Text(stringResource(R.string.inventory_multi_select_clear), maxLines = 1) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    shape = LocalLinkpointLook.current.badgeShape,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_filters_clear"),
                )
            }
        }
        val sectionLabelRes = when (filterState.tab) {
            InventoryTab.INBOX -> R.string.inventory_section_received_items
            InventoryTab.RECENT -> R.string.inventory_section_recent
            InventoryTab.WORN -> R.string.inventory_section_worn
            InventoryTab.LIBRARY -> R.string.inventory_section_library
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
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                val unloadedRefreshFolderId = tabContext.unloadedRefreshFolderId
                ThemedButton(
                    onClick = {
                        if (unloadedRefreshFolderId != null) {
                            triggerManualRefresh(unloadedRefreshFolderId)
                        }
                    },
                    enabled = !loading && !mutationBusy && unloadedRefreshFolderId != null,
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
        val wearableCountInFolder = remember(inv, items, tabContext.canWearFolderOutfit) {
            if (!tabContext.canWearFolderOutfit) {
                0
            } else {
                items.count { InventoryActionLogic.isWearableOrAttachable(inv, it) }
            }
        }
        val outfitFolderId = tabContext.actionFolderId
        if (wearableCountInFolder > 0 && tabContext.canWearFolderOutfit && outfitFolderId != null) {
            val folderFallbackName = stringResource(R.string.social_info_folder_fallback)
            val removeFolderActionLabel = stringResource(R.string.social_info_remove_from_current_outfit)
            val activeFolderName = tabContext.actionFolder?.name ?: folderFallbackName
            OutfitFolderActionBar(
                entityName = activeFolderName,
                enabled = InventoryActionLogic.canMutateOutfit(isConnected = isConnected, isOutfitMutationBusy = isOutfitSwapBusy),
                itemCount = wearableCountInFolder,
                layout = OutfitFolderActionBarLayout.INLINE_CHIPS,
                wearTestTag = "inventory_wear_current_folder",
                addTestTag = "inventory_add_current_folder",
                removeTestTag = "inventory_remove_current_folder",
                removeAccessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel(
                    removeFolderActionLabel,
                    tabContext.actionFolder?.name,
                    fallbackEntity = folderFallbackName,
                ),
                onWear = {
                    if (!InventoryActionLogic.canMutateOutfit(isConnected = isConnected, isOutfitMutationBusy = isOutfitSwapBusy)) {
                        return@OutfitFolderActionBar
                    }
                    val folderName = tabContext.actionFolder?.name ?: folderFallbackName
                    val isLibraryFolder = inv.isLibraryFolder(outfitFolderId)
                    uiScope.launch {
                        val result = host.session.wearOutfitFolderResult(outfitFolderId, replace = true)
                        val outcome = InventoryActionLogic.formatOutfitActionOutcome(ctx, result) { ok ->
                            val libraryDetail = if (isLibraryFolder) ok.detail?.takeIf { it.isNotBlank() } else null
                            when {
                                libraryDetail != null -> libraryDetail

                                ok.itemCount > 0 ->
                                    ctx.resources.getQuantityString(
                                        R.plurals.social_info_outfit_wearing_items,
                                        ok.itemCount,
                                        ok.itemCount,
                                        folderName,
                                    )

                                else -> ctx.getString(R.string.social_info_outfit_no_wearables, folderName)
                            }
                        }
                        InventoryActionLogic.dispatchOutfitActionOutcome(
                            outcome = outcome,
                            onNotice = ::showOutfitNotice,
                            onError = ::showOutfitError,
                        )
                    }
                },
                onAdd = {
                    if (!InventoryActionLogic.canMutateOutfit(isConnected = isConnected, isOutfitMutationBusy = isOutfitSwapBusy)) {
                        return@OutfitFolderActionBar
                    }
                    val folderName = tabContext.actionFolder?.name ?: folderFallbackName
                    val isLibraryFolder = inv.isLibraryFolder(outfitFolderId)
                    uiScope.launch {
                        val result = host.session.wearOutfitFolderResult(outfitFolderId, replace = false)
                        val outcome = InventoryActionLogic.formatOutfitActionOutcome(ctx, result) { ok ->
                            val libraryDetail = if (isLibraryFolder) ok.detail?.takeIf { it.isNotBlank() } else null
                            when {
                                libraryDetail != null -> libraryDetail

                                ok.itemCount > 0 ->
                                    ctx.resources.getQuantityString(
                                        R.plurals.social_info_outfit_added_items,
                                        ok.itemCount,
                                        ok.itemCount,
                                        folderName,
                                    )

                                else -> ctx.getString(R.string.social_info_outfit_no_wearables, folderName)
                            }
                        }
                        InventoryActionLogic.dispatchOutfitActionOutcome(
                            outcome = outcome,
                            onNotice = ::showOutfitNotice,
                            onError = ::showOutfitError,
                        )
                    }
                },
                onRemove = {
                    if (!InventoryActionLogic.canMutateOutfit(isConnected = isConnected, isOutfitMutationBusy = isOutfitSwapBusy)) {
                        return@OutfitFolderActionBar
                    }
                    val folderName = tabContext.actionFolder?.name ?: folderFallbackName
                    val removeFailedFallback = ctx.getString(
                        R.string.social_info_remove_folder_failed_fallback,
                        LocaleFormatters.isolateBidi(folderName),
                    )
                    uiScope.launch {
                        try {
                            val result = host.session.removeOutfitFolderResult(outfitFolderId)
                            val outcome = InventoryActionLogic.formatOutfitActionOutcome(
                                context = ctx,
                                result = result,
                                fallbackErrorMessage = removeFailedFallback,
                            ) { ok ->
                                ok.detail?.takeIf { it.isNotBlank() }
                                    ?: ctx.resources.getQuantityString(
                                        R.plurals.social_info_remove_folder_success_fallback,
                                        ok.itemCount,
                                        ok.itemCount,
                                        LocaleFormatters.isolateBidi(folderName),
                                    )
                            }
                            InventoryActionLogic.dispatchOutfitActionOutcome(
                                outcome = outcome,
                                onNotice = ::showOutfitNotice,
                                onError = ::showOutfitError,
                            )
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            showOutfitError(
                                e.toUserFacingError(
                                    ctx,
                                    fallbackMessage = removeFailedFallback,
                                ),
                            )
                        }
                    }
                },
                trailingContent = if (activeOutfitOperationFolderId == outfitFolderId) {
                    {
                        val busyFolderName = tabContext.actionFolder?.name ?: folderFallbackName
                        CrystalLoader(
                            modifier = Modifier
                                .size(16.dp)
                                .linkpointPoliteStatus("Updating $busyFolderName…")
                                .testTag("inventory_folder_outfit_busy"),
                            variant = CrystalLoaderVariant.Inline,
                            contentDescription = null,
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        val activeGridCacheKey by host.activeGridCacheKey.collectAsState()
        val activeAgentId = host.session.selfId
        val scopedClipboard = inventoryClipboard.filter {
            InventoryClipboardPolicy.matchesSessionScope(
                it,
                activeGridCacheKey = activeGridCacheKey,
                activeAgentId = activeAgentId,
            )
        }
        if (scopedClipboard.isNotEmpty()) {
            val clipboardTargetFolderId = tabContext.actionFolderId?.takeIf {
                !visible.isGlobalSearch && !visible.isRecentView
            }
            val clipboardTargetFolder = clipboardTargetFolderId?.let { inv.folders[it] }
            val canReceivePaste = clipboardTargetFolderId != null &&
                clipboardTargetFolder != null &&
                InventoryClipboardPolicy.canReceivePaste(inv, clipboardTargetFolderId)
            val canPaste = canReceivePaste &&
                InventoryClipboardPolicy.canPasteAny(
                    inv,
                    clipboardTargetFolderId,
                    scopedClipboard,
                    activeGridCacheKey = activeGridCacheKey,
                    activeAgentId = activeAgentId,
                )
            val canPasteAsLink = canReceivePaste &&
                InventoryClipboardPolicy.canPasteAsLinkAny(
                    inv,
                    clipboardTargetFolderId,
                    scopedClipboard,
                    activeGridCacheKey = activeGridCacheKey,
                    activeAgentId = activeAgentId,
                )
            InventoryClipboardBar(
                clipboard = scopedClipboard,
                targetFolderName = clipboardTargetFolder?.name,
                canReceivePaste = canReceivePaste,
                canPaste = canPaste,
                canPasteAsLink = canPasteAsLink,
                pasteEnabled = isConnected && !mutationBusy,
                clearEnabled = !mutationBusy,
                onPaste = {
                    if (isConnected && !mutationBusy && clipboardTargetFolder != null) {
                        onPasteClipboard(clipboardTargetFolder)
                    }
                },
                onPasteAsLink = {
                    if (isConnected && !mutationBusy && clipboardTargetFolder != null) {
                        onPasteClipboardAsLink(clipboardTargetFolder)
                    }
                },
                onClear = {
                    if (!mutationBusy) {
                        onClearClipboard()
                    }
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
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
                        onClick = {
                            val failedFolderId = lastFailedRefreshFolderId
                            if (failedFolderId != null && failedFolderId != current) {
                                triggerManualRefresh(failedFolderId)
                            } else {
                                inventoryLoadAttempt++
                            }
                        },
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
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.InventoryContentListSection(
    host: ViewerHost,
    uiState: InventoryUiState,
    enableCrossPaneDrag: Boolean,
    inv: InventoryState,
    wornWearables: Map<WearableType, List<WornWearable>>,
    wornAttachmentIds: Set<UUID>,
    isOutfitMutationBusy: Boolean,
    listState: LazyListState,
    gridState: LazyGridState,
    path: List<UUID>,
    libraryPath: List<UUID>,
    onPathChange: (List<UUID>) -> Unit,
    onLibraryPathChange: (List<UUID>) -> Unit,
    filterQuery: String,
    onFilterQueryChange: (String) -> Unit,
    nowEpochSec: Long,
    isLibraryTab: Boolean,
    filterState: InventoryFilterState,
    libraryRoot: UUID?,
    clearActiveSelection: () -> Unit,
    clearSearchAndFilters: () -> Unit,
    selectedTargets: List<InventoryTarget>,
    bulkCaps: InventoryBulkCapabilities,
    runBulkOperation: (String, String, suspend ((Int, Int) -> Unit) -> BulkInventoryResult) -> Unit,
    visible: InventoryVisibleEntries,
    folders: List<InventoryFolder>,
    items: List<InventoryItem>,
    handlePrimaryItemTap: (InventoryItem) -> Unit,
) {
    val bulkVerbRestoring = stringResource(R.string.inventory_bulk_verb_restoring)
    val bulkVerbWearing = stringResource(R.string.inventory_bulk_verb_wearing)
    val bulkVerbDetaching = stringResource(R.string.inventory_bulk_verb_detaching)
    val bulkPastRestored = stringResource(R.string.inventory_bulk_past_restored)
    val bulkPastWorn = stringResource(R.string.inventory_bulk_past_worn)
    val bulkPastDetached = stringResource(R.string.inventory_bulk_past_detached)
    val ctx = LocalContext.current
    with(uiState) {
        if (folders.isEmpty() && items.isEmpty() && !loading && error == null) {
            val q = filterQuery.trim()
            val emptyMessage = when {
                q.isNotEmpty() || filterState.hasActiveItemFilter || selectedAssetTypes.isNotEmpty() ->
                    stringResource(R.string.inventory_empty_filtered)

                filterState.tab == InventoryTab.RECENT -> stringResource(R.string.inventory_empty_recent)

                filterState.tab == InventoryTab.WORN -> stringResource(R.string.inventory_empty_worn)

                filterState.tab == InventoryTab.INBOX -> stringResource(R.string.inventory_empty_inbox)

                filterState.tab == InventoryTab.LIBRARY && libraryRoot == null -> stringResource(R.string.inventory_empty_library)

                else -> stringResource(R.string.inventory_folder_empty)
            }
            LinkpointStateBlock(
                message = emptyMessage,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (layoutMode == InventoryLayoutMode.GRID) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 136.dp),
                state = gridState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("inventory_content_grid"),
            ) {
                gridItems(folders, key = { "folder_${it.id}" }) { f ->
                    FolderGridCard(
                        host = host,
                        folder = f,
                        inv = inv,
                        showLocation = visible.isGlobalSearch,
                        isMultiSelectMode = selectionState.isMultiSelectMode,
                        isSelected = f.id in selectionState.selectedIds,
                        isHighlighted = f.id == highlightedEntryId,
                        busy = mutationBusy,
                        onOpen = {
                            clearActiveSelection()
                            if (filterState.tab == InventoryTab.LIBRARY) {
                                if (visible.isGlobalSearch) {
                                    onLibraryPathChange(inv.navigationPathTo(f.id))
                                    clearSearchAndFilters()
                                } else {
                                    onLibraryPathChange(libraryPath + f.id)
                                }
                            } else if (filterState.tab != InventoryTab.ALL) {
                                host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                                onPathChange(inv.navigationPathTo(f.id))
                                onFilterQueryChange("")
                            } else if (visible.isGlobalSearch) {
                                onPathChange(inv.navigationPathTo(f.id))
                                clearSearchAndFilters()
                            } else {
                                onPathChange(path + f.id)
                            }
                        },
                        onOpenActions = { activeSheetTarget = InventoryTarget.Folder(f) },
                        onToggleSelect = { selectionState = selectionState.toggle(f.id) },
                        onEnterMultiSelect = {
                            if (!isLibraryTab) {
                                selectionState = selectionState.enterMultiSelect(f.id)
                            }
                        },
                    )
                }
                gridItems(items, key = { "item_${it.id}" }) { i ->
                    ItemGridCard(
                        host = host,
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
                        isHighlighted = i.id == highlightedEntryId,
                        busy = mutationBusy,
                        enableCrossPaneDrag = enableCrossPaneDrag,
                        onPrimaryTap = { handlePrimaryItemTap(i) },
                        onOpenActions = { activeSheetTarget = InventoryTarget.Item(i) },
                        onToggleSelect = { selectionState = selectionState.toggle(i.id) },
                        onEnterMultiSelect = {
                            if (!isLibraryTab) {
                                selectionState = selectionState.enterMultiSelect(i.id)
                            }
                        },
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("inventory_content_list"),
            ) {
                items(folders, key = { "folder_${it.id}" }) { f ->
                    FolderRow(
                        folder = f,
                        inv = inv,
                        showLocation = visible.isGlobalSearch,
                        isMultiSelectMode = selectionState.isMultiSelectMode,
                        isSelected = f.id in selectionState.selectedIds,
                        isHighlighted = f.id == highlightedEntryId,
                        busy = mutationBusy,
                        onOpen = {
                            clearActiveSelection()
                            if (filterState.tab == InventoryTab.LIBRARY) {
                                if (visible.isGlobalSearch) {
                                    onLibraryPathChange(inv.navigationPathTo(f.id))
                                    clearSearchAndFilters()
                                } else {
                                    onLibraryPathChange(libraryPath + f.id)
                                }
                            } else if (filterState.tab != InventoryTab.ALL) {
                                host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
                                onPathChange(inv.navigationPathTo(f.id))
                                onFilterQueryChange("")
                            } else if (visible.isGlobalSearch) {
                                onPathChange(inv.navigationPathTo(f.id))
                                clearSearchAndFilters()
                            } else {
                                onPathChange(path + f.id)
                            }
                        },
                        onOpenActions = { activeSheetTarget = InventoryTarget.Folder(f) },
                        onToggleSelect = { selectionState = selectionState.toggle(f.id) },
                        onEnterMultiSelect = {
                            if (!isLibraryTab) {
                                selectionState = selectionState.enterMultiSelect(f.id)
                            }
                        },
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
                        isHighlighted = i.id == highlightedEntryId,
                        busy = mutationBusy,
                        enableCrossPaneDrag = enableCrossPaneDrag,
                        onPrimaryTap = { handlePrimaryItemTap(i) },
                        onOpenActions = { activeSheetTarget = InventoryTarget.Item(i) },
                        onToggleSelect = { selectionState = selectionState.toggle(i.id) },
                        onEnterMultiSelect = {
                            if (!isLibraryTab) {
                                selectionState = selectionState.enterMultiSelect(i.id)
                            }
                        },
                    )
                }
            }
        }
        if (selectionState.isMultiSelectMode && selectedTargets.isNotEmpty()) {
            val activeGridCacheKey by host.activeGridCacheKey.collectAsState()
            InventoryBulkActionBar(
                capabilities = bulkCaps,
                busy = mutationBusy,
                outfitMutationBusy = isOutfitMutationBusy,
                progress = bulkProgress,
                progressVerb = bulkActionVerb,
                canCopySelection = InventoryClipboardPolicy.captureSelection(
                    inv,
                    selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item },
                    gridCacheKey = activeGridCacheKey,
                    agentId = host.session.selfId,
                ).isNotEmpty(),
                onCopySelection = {
                    val entries = InventoryClipboardPolicy.captureSelection(
                        inv,
                        selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item },
                        gridCacheKey = host.activeGridCacheKey.value,
                        agentId = host.session.selfId,
                    )
                    if (entries.isNotEmpty()) {
                        host.inventoryClipboard.value = entries
                        outfitNotice = formatInventoryClipboardCopiedNotice(ctx, entries)
                    }
                },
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
                    if (isOutfitMutationBusy) return@InventoryBulkActionBar
                    val wearItems = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item }
                    runBulkOperation(bulkVerbWearing, bulkPastWorn) { onProgress ->
                        host.session.wearOrAddItemsBulkAsync(wearItems, onProgress = onProgress)
                    }
                },
                onDetach = {
                    if (isOutfitMutationBusy) return@InventoryBulkActionBar
                    val detachItems = selectedTargets.mapNotNull { (it as? InventoryTarget.Item)?.item }
                    runBulkOperation(bulkVerbDetaching, bulkPastDetached) { onProgress ->
                        host.session.detachItemsBulkAsync(detachItems, onProgress = onProgress)
                    }
                },
                onShare = { showBulkSharePicker = true },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InventoryContextualActionSheetHost(
    host: ViewerHost,
    ctx: android.content.Context,
    uiState: InventoryUiState,
    inv: InventoryState,
    isOutfitSwapBusy: Boolean,
    crawlProgress: InventoryCrawlProgress,
    uiScope: CoroutineScope,
    filterState: InventoryFilterState,
    clearActiveSelection: () -> Unit,
    clearSearchAndFilters: () -> Unit,
    applyFindOriginalResolution: (FindOriginalResolution) -> Unit,
    runMutation: (String, suspend () -> Unit) -> Unit,
    onPasteClipboard: (InventoryFolder) -> Unit,
    onPasteClipboardAsLink: (InventoryFolder) -> Unit,
    folders: List<InventoryFolder>,
    items: List<InventoryItem>,
) {
    with(uiState) {
        if (showFilterSheet) {
            InventoryFilterSheet(
                filterState = filterState,
                selectedAssetTypes = selectedAssetTypes,
                enabled = !mutationBusy,
                onSelectAssetFilter = { assetFilter ->
                    clearActiveSelection()
                    val next = InventoryChipFilterSelection(baseFilterState, selectedAssetTypes)
                        .selectAssetFilter(assetFilter)
                    baseFilterState = next.filterState
                    selectedAssetTypes = next.selectedAssetTypes
                },
                onToggleExtraAssetType = { chip ->
                    clearActiveSelection()
                    val next = InventoryChipFilterSelection(baseFilterState, selectedAssetTypes)
                        .toggleExtraAssetType(chip.assetType)
                    baseFilterState = next.filterState
                    selectedAssetTypes = next.selectedAssetTypes
                },
                onTogglePermissionFilter = { permFilter ->
                    clearActiveSelection()
                    val next = if (permFilter in baseFilterState.permissionFilters) {
                        baseFilterState.permissionFilters - permFilter
                    } else {
                        baseFilterState.permissionFilters + permFilter
                    }
                    baseFilterState = baseFilterState.copy(permissionFilters = next)
                },
                onToggleIncludeTrash = { checked ->
                    clearActiveSelection()
                    baseFilterState = baseFilterState.copy(includeTrash = checked)
                },
                onReset = { clearSearchAndFilters() },
                onDismiss = { showFilterSheet = false },
            )
        }

        // Long-press / More contextual ModalBottomSheet for folders & items
        activeSheetTarget?.let { target ->
            val clipboard = LocalClipboard.current
            val ctx = LocalContext.current
            val slurlCopiedMsg = stringResource(R.string.world_places_slurl_copied)
            val unresolvedLandmarkMsg = stringResource(R.string.world_places_landmark_unresolved)
            val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
            InventoryActionBottomSheet(
                target = target,
                inv = inv,
                host = host,
                onDismiss = { activeSheetTarget = null },
                onPrimaryLandmarkTeleport = { item ->
                    activeSheetTarget = null
                    confirmLandmarkTeleport = item
                },
                onAboutLandmark = { item ->
                    activeSheetTarget = null
                    confirmLandmarkTeleport = item
                },
                onShowLandmarkOnMap = { item ->
                    activeSheetTarget = null
                    uiScope.launch {
                        val resolvedDest = PlacesUiLogic.resolveLandmarkDestination(
                            item = item,
                            inv = inv,
                            resolvedLandmarks = host.session.resolvedLandmarks.value,
                            mapBlocks = host.session.mapBlocks.value,
                            currentRegion = host.session.region.value,
                            fetchLandmarkAsset = host.session::fetchLandmarkAsset,
                        )
                        if (resolvedDest != null) {
                            host.openLocationOnMap(resolvedDest.destination)
                        } else {
                            outfitNotice = unresolvedLandmarkMsg
                        }
                    }
                },
                onCopyLandmarkSlurl = { item ->
                    activeSheetTarget = null
                    uiScope.launch {
                        val resolvedDest = PlacesUiLogic.resolveLandmarkDestination(
                            item = item,
                            inv = inv,
                            resolvedLandmarks = host.session.resolvedLandmarks.value,
                            mapBlocks = host.session.mapBlocks.value,
                            currentRegion = host.session.region.value,
                            fetchLandmarkAsset = host.session::fetchLandmarkAsset,
                        )
                        if (resolvedDest != null) {
                            clipboard.setClipEntry(
                                ClipData.newPlainText("SLurl", resolvedDest.slurl).toClipEntry(),
                            )
                            outfitNotice = slurlCopiedMsg
                        } else {
                            outfitNotice = unresolvedLandmarkMsg
                        }
                    }
                },
                onToggleLandmarkFavorite = { item, currentlyPinned ->
                    activeSheetTarget = null
                    if (host.session.state.value != ConnectionState.CONNECTED) {
                        outfitNotice = disconnectedMsg
                    } else if (currentlyPinned) {
                        host.session.unpinLandmarkFromFavorites(item.id)
                        outfitNotice = ctx.getString(R.string.inventory_landmark_unpinned_notice, item.name)
                    } else {
                        host.session.pinLandmarkToFavorites(item.id)
                        outfitNotice = ctx.getString(R.string.inventory_landmark_pinned_notice, item.name)
                    }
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
                onPreviewMedia = { item ->
                    activeSheetTarget = null
                    previewingMedia = item
                },
                onEditNotecard = { item ->
                    activeSheetTarget = null
                    editingNotecardReloadNonce = 0
                    editingNotecardError = null
                    editingNotecardItem = item
                },
                onOpenScript = { item ->
                    activeSheetTarget = null
                    editingScriptIsNewState.value = false
                    editingScript = item
                },
                onEditGesture = { item ->
                    activeSheetTarget = null
                    editingGestureItem = item
                },
                onNewNotecard = { folderId ->
                    activeSheetTarget = null
                    notecardEditorMode = NotecardEditMode.Create(folderId)
                },
                onNewScript = { folderId ->
                    activeSheetTarget = null
                    runMutation("create script") {
                        val created = host.session.createScriptAsync(folderId = folderId)
                        editingScriptIsNewState.value = true
                        editingScript = created
                    }
                },
                onNewClothes = { folderId ->
                    activeSheetTarget = null
                    createMenuStateHolder.value = InventoryCreateMenuState(
                        folderId = folderId,
                        initialPage = InventoryCreateMenuPage.CLOTHES,
                    )
                },
                onNewBodyParts = { folderId ->
                    activeSheetTarget = null
                    createMenuStateHolder.value = InventoryCreateMenuState(
                        folderId = folderId,
                        initialPage = InventoryCreateMenuPage.BODY_PARTS,
                    )
                },
                onWearFolderOutfit = { folder, replace ->
                    if (!InventoryActionLogic.canMutateOutfit(
                            isConnected = host.session.state.value == ConnectionState.CONNECTED,
                            isOutfitMutationBusy = isOutfitSwapBusy,
                        )
                    ) {
                        return@InventoryActionBottomSheet
                    }
                    activeSheetTarget = null
                    val isLibraryFolder = inv.isLibraryFolder(folder.id)
                    uiScope.launch {
                        val result = host.session.wearOutfitFolderResult(folder.id, replace = replace)
                        val outcome = InventoryActionLogic.formatOutfitActionOutcome(ctx, result) { ok ->
                            val libraryDetail = if (isLibraryFolder) ok.detail?.takeIf { it.isNotBlank() } else null
                            if (libraryDetail != null) {
                                libraryDetail
                            } else {
                                if (ok.itemCount > 0) {
                                    ctx.resources.getQuantityString(
                                        if (replace) {
                                            R.plurals.social_info_outfit_wearing_items
                                        } else {
                                            R.plurals.social_info_outfit_added_items
                                        },
                                        ok.itemCount,
                                        ok.itemCount,
                                        folder.name,
                                    )
                                } else {
                                    ctx.getString(R.string.social_info_outfit_no_wearables, folder.name)
                                }
                            }
                        }
                        InventoryActionLogic.dispatchOutfitActionOutcome(
                            outcome = outcome,
                            onNotice = ::showOutfitNotice,
                            onError = ::showOutfitError,
                        )
                    }
                },
                onRemoveFolderOutfit = { folder ->
                    if (!InventoryActionLogic.canMutateOutfit(
                            isConnected = host.session.state.value == ConnectionState.CONNECTED,
                            isOutfitMutationBusy = isOutfitSwapBusy,
                        )
                    ) {
                        return@InventoryActionBottomSheet
                    }
                    activeSheetTarget = null
                    val removeFailedFallback = ctx.getString(
                        R.string.social_info_remove_folder_failed_fallback,
                        LocaleFormatters.isolateBidi(folder.name),
                    )
                    uiScope.launch {
                        try {
                            val result = host.session.removeOutfitFolderResult(folder.id)
                            val outcome = InventoryActionLogic.formatOutfitActionOutcome(
                                context = ctx,
                                result = result,
                                fallbackErrorMessage = removeFailedFallback,
                            ) { ok ->
                                ok.detail?.takeIf { it.isNotBlank() }
                                    ?: ctx.resources.getQuantityString(
                                        R.plurals.social_info_remove_folder_success_fallback,
                                        ok.itemCount,
                                        ok.itemCount,
                                        LocaleFormatters.isolateBidi(folder.name),
                                    )
                            }
                            InventoryActionLogic.dispatchOutfitActionOutcome(
                                outcome = outcome,
                                onNotice = ::showOutfitNotice,
                                onError = ::showOutfitError,
                            )
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            showOutfitError(
                                e.toUserFacingError(
                                    ctx,
                                    fallbackMessage = removeFailedFallback,
                                ),
                            )
                        }
                    }
                },
                onOpenAttachmentPicker = { item ->
                    activeSheetTarget = null
                    attachPickerItem = item
                },
                onOutfitNotice = ::showOutfitNotice,
                onOutfitError = ::showOutfitError,
                onUnpackBox = { item ->
                    if (host.unpackProgress.value !is UnpackProgressState.Working) {
                        activeSheetTarget = null
                        host.unpackBoxItem(item)
                    }
                },
                onRezItem = { item ->
                    activeSheetTarget = null
                    val result = host.session.rezInventoryItemResult(item)
                    outfitNotice = InventoryActionLogic.formatOutfitActionResult(ctx, result) { ok ->
                        ok.detail?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.world_drop_rezzed_in_world, item.name)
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
                onCopyToClipboard = { item ->
                    activeSheetTarget = null
                    val clipboardItem = InventoryClipboardItem.from(
                        item,
                        gridCacheKey = host.activeGridCacheKey.value,
                        agentId = host.session.selfId,
                    )
                    host.inventoryClipboard.value = listOf(clipboardItem)
                    outfitNotice = formatInventoryClipboardCopiedNotice(ctx, listOf(clipboardItem))
                },
                onPasteIntoFolder = { folder ->
                    activeSheetTarget = null
                    onPasteClipboard(folder)
                },
                onPasteLinkIntoFolder = { folder ->
                    activeSheetTarget = null
                    onPasteClipboardAsLink(folder)
                },
                onShare = { t ->
                    activeSheetTarget = null
                    sharingTarget = t
                },
                onFindOriginal = { item ->
                    activeSheetTarget = null
                    val isCrawlComplete = !crawlProgress.isCrawling &&
                        inv.unloadedFolderCount == 0 &&
                        InventoryActionLogic.unloadedLibraryFolderCount(inv) == 0
                    applyFindOriginalResolution(
                        InventoryActionLogic.resolveFindOriginal(
                            state = inv,
                            item = item,
                            isCrawlComplete = isCrawlComplete,
                        ),
                    )
                },
                onFindAllLinks = { t ->
                    activeSheetTarget = null
                    val defaultRootLabel = ctx.getString(R.string.social_info_my_inventory)
                    val defaultFolderLabel = ctx.getString(R.string.social_info_folder_fallback)
                    val src = when (t) {
                        is InventoryTarget.Item -> linkManagerSourceForItem(
                            state = inv,
                            item = t.item,
                            defaultRootLabel = defaultRootLabel,
                            defaultFolderLabel = defaultFolderLabel,
                        )

                        is InventoryTarget.Folder -> linkManagerSourceForFolder(
                            state = inv,
                            folderId = t.folder.id,
                            defaultRootLabel = defaultRootLabel,
                            defaultFolderLabel = defaultFolderLabel,
                        )
                    }
                    linkManagerRequest = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.FIND_LINKS,
                        source = src,
                    )
                },
                onReplaceLinks = { item ->
                    activeSheetTarget = null
                    linkManagerRequest = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(
                            state = inv,
                            item = item,
                            defaultRootLabel = ctx.getString(R.string.social_info_my_inventory),
                            defaultFolderLabel = ctx.getString(R.string.social_info_folder_fallback),
                        ),
                    )
                },
                onCleanupBrokenLinks = {
                    activeSheetTarget = null
                    linkManagerRequest = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.BROKEN_LINKS,
                        source = null,
                    )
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
                        val myInventoryLabel = ctx.getString(R.string.social_info_my_inventory)
                        val destLabel = host.session.inventory.value.folders[destId]?.name?.ifBlank { myInventoryLabel } ?: myInventoryLabel
                        outfitNotice = ctx.getString(R.string.social_info_notice_restored_item, t.name, destLabel)
                    }
                },
                onMoveToTrash = { t ->
                    activeSheetTarget = null
                    host.inventoryClipboard.value = when (t) {
                        is InventoryTarget.Item ->
                            InventoryClipboardPolicy.pruneOnItemsDeleted(
                                host.inventoryClipboard.value,
                                listOf(t.item.id),
                            )

                        is InventoryTarget.Folder ->
                            InventoryClipboardPolicy.pruneOnFolderDeleted(
                                inv,
                                host.inventoryClipboard.value,
                                t.folder.id,
                            )
                    }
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
                onEmptyLostAndFoundRequest = {
                    activeSheetTarget = null
                    confirmEmptyLostAndFound = true
                },
                onApplySettingsLocally = { item ->
                    activeSheetTarget = null
                    uiScope.launch {
                        try {
                            val applied = host.applyInventorySettingsLocally(item)
                            outfitNotice = if (applied != null) {
                                ctx.getString(R.string.social_info_notice_applied_settings_local, item.name)
                            } else {
                                ctx.getString(R.string.social_info_notice_env_restricted_rlva)
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            outfitNotice = e.toUserFacingError(ctx, fallbackResId = R.string.social_info_notice_apply_settings_failed)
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
                        outfitNotice = ctx.getString(R.string.social_info_notice_env_restricted_rlva)
                    } else {
                        host.openEepEditorWithSettingsItem(item)
                    }
                },
                onUseSharedEnvironment = {
                    activeSheetTarget = null
                    if (!host.session.rlva.canSetEnvironment()) {
                        outfitNotice = ctx.getString(R.string.social_info_notice_env_restricted_rlva)
                    } else {
                        host.useSharedEnvironment()
                        outfitNotice = ctx.getString(R.string.social_info_notice_restored_env)
                    }
                },
                onChangeThumbnail = { t ->
                    activeSheetTarget = null
                    changeThumbnailTarget = t
                },
            )
        }
    }
}

@Composable
private fun InventoryOrganizeDialogsHost(
    host: ViewerHost,
    ctx: android.content.Context,
    uiState: InventoryUiState,
    inv: InventoryState,
    uiScope: CoroutineScope,
    trashId: UUID?,
    lostAndFoundId: UUID?,
    runMutation: (String, suspend () -> Unit) -> Unit,
    folders: List<InventoryFolder>,
) {
    with(uiState) {
        confirmApplySettingsParcel?.let { settingsItem ->
            val parcel by host.session.parcel.collectAsState()
            val parcelName = parcel?.name?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.world_current_parcel_fallback)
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
                                outfitNotice = ctx.getString(R.string.social_info_notice_no_active_parcel)
                            } else if (assetId == null) {
                                outfitNotice = ctx.getString(R.string.social_info_notice_invalid_settings_uuid)
                            } else {
                                uiScope.launch {
                                    try {
                                        val _ = host.session.applySettingsAssetToGrid(assetId, parcelLocalId = targetParcelId)
                                        host.setPhototoolsSkyPreset(preset = "Region", activeAssetId = null)
                                        outfitNotice = ctx.getString(
                                            R.string.social_info_notice_applied_settings_parcel,
                                            settingsItem.name,
                                            parcelName,
                                        )
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        outfitNotice = e.toUserFacingError(ctx, fallbackResId = R.string.social_info_notice_parcel_eep_failed)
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
                        LocaleFormatters.isolateBidi(settingsItem.name),
                        LocaleFormatters.isolateBidi(parcelName),
                    ),
                )
            }
        }

        // Share Item / Folder Resident Picker Dialog
        sharingTarget?.let { target ->
            val rlvaEnabled by host.rlvaEnabled.collectAsState()
            val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
            val rlvaAllowsShare = remember(rlvaEnabled, rlvaRestrictions) {
                !rlvaEnabled || host.session.rlva.canShareWithAnyResident()
            }
            val shareCaps = remember(inv, target, rlvaAllowsShare) {
                InventoryActionLogic.capabilitiesFor(inv, target, rlvaAllowsShare = rlvaAllowsShare)
            }
            val shareFailedMsg = stringResource(R.string.inventory_share_failed)
            val subtreeLoadFailedMsg = stringResource(R.string.inventory_share_subtree_load_failed)
            val shareSuccessTemplate = stringResource(R.string.inventory_share_success, LocaleFormatters.isolateBidi(target.name), "%s")
            var subtreeLoadInProgress by remember(target.id) { mutableStateOf(false) }
            var subtreeLoadError by remember(target.id) { mutableStateOf<String?>(null) }

            LaunchedEffect(target.id, shareCaps.hasUnloadedShareSubtree) {
                if (target is InventoryTarget.Folder && shareCaps.hasUnloadedShareSubtree && subtreeLoadError == null) {
                    subtreeLoadInProgress = true
                    try {
                        host.session.fetchInventorySubtreeAsync(target.folder.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        subtreeLoadError = e.toUserFacingError(ctx, fallbackMessage = subtreeLoadFailedMsg)
                    } finally {
                        subtreeLoadInProgress = false
                    }
                }
            }

            val isVerifyingShare =
                subtreeLoadInProgress || (shareCaps.hasUnloadedShareSubtree && subtreeLoadError == null)
            val shareBlockedMessage = when {
                subtreeLoadError != null -> subtreeLoadError

                !shareCaps.canShare -> InventoryActionLogic.shareValidationError(inv, target, rlvaAllowsShare = rlvaAllowsShare)
                    ?.let { ctx.getString(it.messageResId) }
                    ?: shareFailedMsg

                else -> null
            }

            ResidentPickerDialog(
                target = target,
                requiresNoCopyConfirm = shareCaps.requiresNoCopyTransferConfirm,
                host = host,
                isVerifyingShare = isVerifyingShare,
                shareBlockedMessage = shareBlockedMessage,
                onDismiss = { sharingTarget = null },
                onConfirmShare = { recipientId, recipientName ->
                    sharingTarget = null
                    when (target) {
                        is InventoryTarget.Item -> {
                            try {
                                val _ = host.session.shareInventoryItem(target.item.id, recipientId, recipientName)
                                outfitNotice = shareSuccessTemplate.replace("%s", recipientName)
                            } catch (e: Exception) {
                                error = e.toUserFacingError(ctx, fallbackMessage = shareFailedMsg)
                            }
                        }

                        is InventoryTarget.Folder -> {
                            runMutation("share folder") {
                                try {
                                    val _ = host.session.shareInventoryFolderAsync(
                                        target.folder.id,
                                        recipientId,
                                        recipientName,
                                    )
                                    outfitNotice = shareSuccessTemplate.replace("%s", recipientName)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.toUserFacingError(ctx, fallbackMessage = shareFailedMsg)
                                }
                            }
                        }
                    }
                },
            )
        }

        // Item Properties Modal Bottom Sheet
        propertiesItem?.let { item ->
            val latestItem = inv.findItem(item.id) ?: item
            val savedMsg = stringResource(R.string.inventory_properties_saved, LocaleFormatters.isolateBidi(latestItem.name))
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
                            propertiesFeedback = AsyncActionFeedback.Error(
                                e.toUserFacingError(ctx, fallbackMessage = saveFailedMsg),
                            )
                        }
                    }
                },
                onCopiedUuid = { label ->
                    outfitNotice = copiedUuidTemplate.replace("%s", label)
                },
                readOnly = InventoryPropertiesEditorLogic.readOnlyReason(latestItem, inv) != null,
            )
        }

        // Create Folder Dialog
        createFolderParentId?.let { parentId ->
            val parentName = inv.folders[parentId]?.name ?: stringResource(R.string.social_info_inventory_fallback)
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
                Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                    Text(
                        text = stringResource(R.string.social_info_inside_folder, LocaleFormatters.isolateBidi(parentName)),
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
                title = stringResource(
                    if (isFolder) {
                        R.string.social_info_rename_folder_title
                    } else {
                        R.string.social_info_rename_item_title
                    },
                ),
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
                title = stringResource(R.string.social_info_move_named, LocaleFormatters.isolateBidi(target.name)),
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
                title = stringResource(R.string.social_info_copy_named, LocaleFormatters.isolateBidi(item.name)),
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
                        outfitNotice = ctx.getString(R.string.social_info_notice_copied_item, item.name, destLabel)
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
                title = stringResource(R.string.social_info_create_link_for, LocaleFormatters.isolateBidi(item.name)),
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
                        outfitNotice = ctx.getString(R.string.social_info_notice_created_link, item.name, destLabel)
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
                            host.inventoryClipboard.value = when (target) {
                                is InventoryTarget.Item ->
                                    InventoryClipboardPolicy.pruneOnItemsDeleted(
                                        host.inventoryClipboard.value,
                                        listOf(target.item.id),
                                    )

                                is InventoryTarget.Folder ->
                                    InventoryClipboardPolicy.pruneOnFolderDeleted(
                                        inv,
                                        host.inventoryClipboard.value,
                                        target.folder.id,
                                    )
                            }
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
                Text(stringResource(R.string.social_info_permanently_delete_named, LocaleFormatters.isolateBidi(target.name)))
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

        // Empty Lost and Found Confirmation Dialog
        if (confirmEmptyLostAndFound && lostAndFoundId != null) {
            ThemedDialog(
                title = stringResource(R.string.social_info_empty_lost_and_found),
                onDismissRequest = { confirmEmptyLostAndFound = false },
                modifier = Modifier.testTag("inventory_empty_lost_and_found_dialog"),
                confirmButton = {
                    ThemedButton(
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        onClick = {
                            confirmEmptyLostAndFound = false
                            val prePurgeState = host.session.inventory.value
                            runMutation("empty Lost and Found") {
                                host.session.purgeInventoryFolderAsync(lostAndFoundId)
                                host.inventoryClipboard.value = InventoryClipboardPolicy.pruneOnFolderDeleted(
                                    prePurgeState,
                                    host.inventoryClipboard.value,
                                    lostAndFoundId,
                                )
                            }
                        },
                    ) { Text(stringResource(R.string.social_info_empty_lost_and_found_2)) }
                },
                dismissButton = {
                    ThemedButton(onClick = { confirmEmptyLostAndFound = false }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
                },
            ) {
                Text(stringResource(R.string.social_info_permanently_delete_all_lost_and_found))
            }
        }
    }
}

@Composable
private fun InventoryPreviewAndEditorModalsHost(
    host: ViewerHost,
    ctx: android.content.Context,
    uiState: InventoryUiState,
    inv: InventoryState,
    items: List<InventoryItem>,
) {
    with(uiState) {
        // About Landmark Inspector Bottom Sheet
        confirmLandmarkTeleport?.let { landmark ->
            InventoryLandmarkInspectorSheet(
                landmark = landmark,
                inv = inv,
                host = host,
                onDismiss = { confirmLandmarkTeleport = null },
                onNotice = { message -> outfitNotice = message },
            )
        }

        // Notecard UTF-8 Reader Bottom Sheet (with embedded items copy, direct open, & SLurl extraction)
        readingNotecard?.let { notecard ->
            val isNestedNotecard = notecard.parentId == Messages.NULL_UUID
            fun embeddedAsInventoryItem(embedded: NotecardEmbeddedItem): InventoryItem = InventoryItem(
                id = embedded.itemId,
                parentId = Messages.NULL_UUID,
                name = embedded.name,
                assetType = embedded.assetType,
                invType = if (embedded.invType >= 0) embedded.invType else embedded.assetType,
                description = embedded.description,
                assetId = embedded.assetId,
            )
            NotecardReaderBottomSheet(
                notecardKey = Triple(notecard.id, notecard.assetId, notecardReloadNonce),
                title = notecard.name,
                loading = notecardLoading,
                error = notecardError,
                body = notecardBody,
                embeddedItems = notecardEmbeddedItems,
                canEdit = !isNestedNotecard && InventoryActionLogic.canEditInventoryItem(inv, notecard),
                onDismiss = { readingNotecard = null },
                onRetryLoad = { notecardReloadNonce++ },
                onEdit = {
                    val currentBody = notecardBody ?: return@NotecardReaderBottomSheet
                    readingNotecard = null
                    notecardEditorMode = NotecardEditMode.Edit(
                        item = notecard,
                        initialText = currentBody,
                        embeddedItemsBlock = notecardEmbeddedItemsBlock,
                        embeddedItemCount = notecardEmbeddedItemCount,
                        embeddedItems = notecardEmbeddedItems,
                    )
                },
                onTeleportSlurl = { dest ->
                    readingNotecard = null
                    host.pendingTeleportPrompt.value = dest
                },
                onCopyItem = { embeddedItem ->
                    val _ = host.session.copyInventoryFromNotecardAsync(
                        notecardItemId = notecard.id,
                        embeddedItem = embeddedItem,
                    )
                },
                onTeleportLandmark = { embeddedItem ->
                    confirmLandmarkTeleport = embeddedAsInventoryItem(embeddedItem)
                },
                onPreviewTexture = { embeddedItem ->
                    previewingTexture = embeddedAsInventoryItem(embeddedItem)
                },
                onPreviewSound = { embeddedItem ->
                    previewingMedia = embeddedAsInventoryItem(embeddedItem)
                },
                onOpenNotecard = { embeddedItem ->
                    readingNotecard = embeddedAsInventoryItem(embeddedItem)
                },
            )
        }

        // Inline Zoomable Texture Preview Modal
        previewingTexture?.let { texItem ->
            InventoryTexturePreviewDialog(
                host = host,
                item = texItem,
                onDismiss = { previewingTexture = null },
            )
        }

        // Dedicated Sound & Animation Preview Bottom Sheet
        previewingMedia?.let { mediaItem ->
            InventoryMediaPreviewSheet(
                item = mediaItem,
                inv = inv,
                host = host,
                onDismiss = { previewingMedia = null },
                onOpenMoreActions = { targetItem -> activeSheetTarget = InventoryTarget.Item(targetItem) },
                onAddAnimationToAo = { animItem -> addToAoItem = animItem },
            )
        }

        // Inventory LSL Script Editor Modal (compiles via UpdateScriptAgent)
        editingScript?.let { scriptItem ->
            val resolvedScript = inv.resolveItem(scriptItem)
            LslScriptEditorDialog(
                host = host,
                inventoryItem = resolvedScript,
                onDismiss = {
                    editingScript = null
                    editingScriptIsNewState.value = false
                },
                readOnly = !InventoryActionLogic.canEditInventoryItem(inv, scriptItem),
                isNewScript = editingScriptIsNewState.value,
            )
        }

        // Inventory Gesture Editor Modal (uploads via UpdateGestureAgentInventory)
        editingGestureItem?.let { gestureItem ->
            GestureEditorLoaderDialog(
                host = host,
                item = gestureItem,
                onDismiss = { editingGestureItem = null },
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
                                label = stringResource(R.string.commerce_notecard_loading_label),
                            )
                        }

                        editingNotecardError != null -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .testTag("inventory_notecard_edit_load_error"),
                                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                    val isLibraryItem = inv.isLibraryItem(inv.resolveItem(pendingAttach))
                    val result = host.session.attachInventoryItemResult(pendingAttach, encodedPt)
                    val outcome = InventoryActionLogic.formatOutfitActionOutcome(ctx, result) { ok ->
                        ok.detail?.takeIf { isLibraryItem && it.isNotBlank() } ?: ctx.getString(
                            if (add) {
                                R.string.social_info_notice_added_to_point
                            } else {
                                R.string.social_info_notice_attached_to_point
                            },
                            pendingAttach.name,
                            ptName,
                        )
                    }
                    InventoryActionLogic.dispatchOutfitActionOutcome(
                        outcome = outcome,
                        onNotice = ::showOutfitNotice,
                        onError = ::showOutfitError,
                    )
                    attachPickerItem = null
                },
            )
        }
    }
}

@Composable
private fun InventoryBulkActionDialogsHost(
    host: ViewerHost,
    ctx: android.content.Context,
    uiState: InventoryUiState,
    inv: InventoryState,
    selectedTargets: List<InventoryTarget>,
    bulkCaps: InventoryBulkCapabilities,
    runBulkOperation: (String, String, suspend ((Int, Int) -> Unit) -> BulkInventoryResult) -> Unit,
) {
    val bulkVerbMoving = stringResource(R.string.inventory_bulk_verb_moving)
    val bulkVerbDeleting = stringResource(R.string.inventory_bulk_verb_deleting)
    val bulkVerbPurging = stringResource(R.string.inventory_bulk_verb_purging)
    val bulkVerbSharing = stringResource(R.string.inventory_bulk_verb_sharing)
    val bulkPastMoved = stringResource(R.string.inventory_bulk_past_moved)
    val bulkPastTrashed = stringResource(R.string.inventory_bulk_past_trashed)
    val bulkPastDeleted = stringResource(R.string.inventory_bulk_past_deleted)
    val bulkPastShared = stringResource(R.string.inventory_bulk_past_shared)
    with(uiState) {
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
                            host.inventoryClipboard.value = folderIds.fold(
                                InventoryClipboardPolicy.pruneOnItemsDeleted(
                                    host.inventoryClipboard.value,
                                    itemIds,
                                ),
                            ) { entries, folderId ->
                                InventoryClipboardPolicy.pruneOnFolderDeleted(inv, entries, folderId)
                            }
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
                            host.inventoryClipboard.value = folderIds.fold(
                                InventoryClipboardPolicy.pruneOnItemsDeleted(
                                    host.inventoryClipboard.value,
                                    itemIds,
                                ),
                            ) { entries, folderId ->
                                InventoryClipboardPolicy.pruneOnFolderDeleted(inv, entries, folderId)
                            }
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
        if (showBulkSharePicker && selectedTargets.isNotEmpty()) {
            val rlvaEnabled by host.rlvaEnabled.collectAsState()
            val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
            val rlvaAllowsShare = remember(rlvaEnabled, rlvaRestrictions) {
                !rlvaEnabled || host.session.rlva.canShareWithAnyResident()
            }
            val count = selectedTargets.size
            val selectedFolderIds = remember(selectedTargets) {
                selectedTargets.mapNotNull { (it as? InventoryTarget.Folder)?.folder?.id }
            }
            val shareFailedMsg = stringResource(R.string.inventory_share_failed)
            val subtreeLoadFailedMsg = stringResource(R.string.inventory_share_subtree_load_failed)
            var bulkSubtreeLoadInProgress by remember(selectedFolderIds) { mutableStateOf(false) }
            var bulkSubtreeLoadError by remember(selectedFolderIds) { mutableStateOf<String?>(null) }

            LaunchedEffect(selectedFolderIds, bulkCaps.hasUnloadedShareSubtree) {
                if (selectedFolderIds.isNotEmpty() && bulkCaps.hasUnloadedShareSubtree && bulkSubtreeLoadError == null) {
                    bulkSubtreeLoadInProgress = true
                    try {
                        host.session.fetchInventorySubtreesAsync(selectedFolderIds)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        bulkSubtreeLoadError = e.toUserFacingError(ctx, fallbackMessage = subtreeLoadFailedMsg)
                    } finally {
                        bulkSubtreeLoadInProgress = false
                    }
                }
            }

            val isVerifyingBulkShare =
                bulkSubtreeLoadInProgress || (bulkCaps.hasUnloadedShareSubtree && bulkSubtreeLoadError == null)
            val bulkShareBlockedMessage = when {
                bulkSubtreeLoadError != null -> bulkSubtreeLoadError

                !bulkCaps.canShare -> InventoryActionLogic.bulkShareValidationError(inv, selectedTargets, rlvaAllowsShare = rlvaAllowsShare)
                    ?.let { ctx.getString(it.messageResId) }
                    ?: shareFailedMsg

                else -> null
            }

            ResidentPickerDialog(
                target = null,
                requiresNoCopyConfirm = bulkCaps.requiresNoCopyTransferConfirm,
                host = host,
                dialogTitleOverride = pluralStringResource(R.plurals.inventory_bulk_share_title, count, count),
                noCopyNameOverride = pluralStringResource(R.plurals.inventory_bulk_share_nocopy_label, count, count),
                isVerifyingShare = isVerifyingBulkShare,
                shareBlockedMessage = bulkShareBlockedMessage,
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
}

@Composable
private fun InventoryBulkActionBar(
    capabilities: InventoryBulkCapabilities,
    busy: Boolean,
    outfitMutationBusy: Boolean = false,
    progress: Pair<Int, Int>?,
    progressVerb: String?,
    canCopySelection: Boolean,
    onCopySelection: () -> Unit,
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
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                ThemedFlowActionRow {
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
                    ThemedButton(
                        onClick = onCopySelection,
                        enabled = !busy && canCopySelection,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_bulk_copy"),
                    ) {
                        Icon(
                            Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.inventory_action_copy))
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
                            enabled = !busy && !outfitMutationBusy,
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
                            enabled = !busy && !outfitMutationBusy,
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
internal fun FolderRow(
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
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    SkinCheckboxIndicator(checked = isSelected, enabled = !busy)
                    Icon(Icons.Filled.Folder, contentDescription = stringResource(R.string.notecard_asset_type_folder))
                }
            } else {
                Icon(Icons.Filled.Folder, contentDescription = stringResource(R.string.notecard_asset_type_folder))
            }
        },
        trailingContent = if (isMultiSelectMode) {
            null
        } else {
            {
                ThemedEntityIconButton(
                    icon = Icons.Filled.MoreVert,
                    actionLabel = stringResource(R.string.social_info_folder_actions),
                    entityName = folder.name,
                    enabled = !busy,
                    onClick = onOpenActions,
                )
            }
        },
        containerColor = when {
            isMultiSelectMode && isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.16f)
            isHighlighted -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
            else -> Color.Transparent
        },
        modifier = (
            if (isMultiSelectMode) {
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
            ).then(highlightTagModifier),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ItemRow(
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
    val wornLayerLabel = wornWearable?.let { stringResource(it.wearableType.labelRes()) }
    val resolvedWearableLabel = inv.resolveWearableType(item)?.let { stringResource(it.labelRes()) }
    val subtitle = remember(item, inv, showLocation, relativeAge, wornWearable, isAttached, wornLayerLabel, resolvedWearableLabel) {
        if (wornWearable != null) {
            buildString {
                append("Worn · ${wornLayerLabel.orEmpty()} layer")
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
                resolvedWearableLabel?.let { wtLabel ->
                    append(" · ")
                    append(wtLabel)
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
    val leadingIcon = remember(effectiveType) { inventoryItemLeadingIcon(effectiveType) }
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
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                            shape = LocalLinkpointLook.current.badgeShape,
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
                        actionLabel = stringResource(R.string.social_info_item_actions),
                        entityName = item.name,
                        enabled = !busy,
                        onClick = onOpenActions,
                    )
                }
            }
        },
        containerColor = when {
            isMultiSelectMode && isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.16f)
            isHighlighted -> MaterialTheme.colorScheme.subtleContainerTint(ContainerTone.PRIMARY)
            else -> Color.Transparent
        },
        modifier = (
            if (isMultiSelectMode) {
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
            ).then(
            if (enableCrossPaneDrag && !isMultiSelectMode && !busy) {
                Modifier.dragAndDropSource(
                    transferData = { InventoryDragPayload.fromItem(item, inv).toTransferData() },
                )
            } else {
                Modifier
            },
        ).then(if (isHighlighted) Modifier.testTag("inventory_highlighted_row") else Modifier),
    )
}

internal enum class InventoryCreateMenuPage {
    ROOT,
    CLOTHES,
    BODY_PARTS,
}

private data class InventoryCreateMenuState(
    val folderId: UUID,
    val initialPage: InventoryCreateMenuPage = InventoryCreateMenuPage.ROOT,
)

@Composable
private fun InventoryCreateMenuHost(
    menuState: InventoryCreateMenuState?,
    inv: InventoryState,
    onDismiss: () -> Unit,
    onNewFolder: (UUID) -> Unit,
    onNewNotecard: (UUID) -> Unit,
    onNewScript: (UUID) -> Unit,
    onCreateWearable: (UUID, WearableType) -> Unit,
    onUploadLocalAsset: (UUID) -> Unit,
) {
    if (menuState == null) return
    val defaultInventoryName = stringResource(R.string.social_info_inventory_fallback)
    val folderName = inv.folders[menuState.folderId]?.name?.ifBlank { defaultInventoryName } ?: defaultInventoryName
    InventoryCreateMenuBottomSheet(
        folderId = menuState.folderId,
        folderName = folderName,
        initialPage = menuState.initialPage,
        onDismiss = onDismiss,
        onNewFolder = onNewFolder,
        onNewNotecard = onNewNotecard,
        onNewScript = onNewScript,
        onCreateWearable = onCreateWearable,
        onUploadLocalAsset = onUploadLocalAsset,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventoryCreateMenuBottomSheet(
    folderId: UUID,
    folderName: String,
    initialPage: InventoryCreateMenuPage,
    onDismiss: () -> Unit,
    onNewFolder: (UUID) -> Unit,
    onNewNotecard: (UUID) -> Unit,
    onNewScript: (UUID) -> Unit,
    onCreateWearable: (UUID, WearableType) -> Unit,
    onUploadLocalAsset: (UUID) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var currentPage by remember(folderId, initialPage) { mutableStateOf(initialPage) }
    val clothingTypes = remember { WearableType.entries.filterNot { it.isBodyPart }.sortedBy { it.code } }
    val bodyPartTypes = remember { WearableType.entries.filter { it.isBodyPart }.sortedBy { it.code } }

    val sheetTitle = when (currentPage) {
        InventoryCreateMenuPage.ROOT -> stringResource(R.string.inventory_create_menu_title, LocaleFormatters.isolateBidi(folderName))
        InventoryCreateMenuPage.CLOTHES -> stringResource(R.string.inventory_create_new_clothes)
        InventoryCreateMenuPage.BODY_PARTS -> stringResource(R.string.inventory_create_new_body_parts)
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        paneTitleText = sheetTitle,
        sheetState = sheetState,
        modifier = Modifier.testTag("inventory_create_menu_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                if (currentPage != InventoryCreateMenuPage.ROOT && initialPage == InventoryCreateMenuPage.ROOT) {
                    ThemedIconButton(
                        onClick = { currentPage = InventoryCreateMenuPage.ROOT },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inventory_create_menu_back"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.chat_action_back_cd),
                        )
                    }
                }
                Text(
                    text = sheetTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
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
                when (currentPage) {
                    InventoryCreateMenuPage.ROOT -> {
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.social_info_new_folder)) },
                            leadingContent = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { onNewFolder(folderId) }
                                .testTag("inventory_new_folder"),
                        )
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.inventory_create_new_notecard)) },
                            leadingContent = { Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { onNewNotecard(folderId) }
                                .testTag("inventory_new_notecard"),
                        )
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.inventory_create_new_script)) },
                            leadingContent = { Icon(Icons.Filled.Code, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { onNewScript(folderId) }
                                .testTag("inventory_new_script"),
                        )
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.inventory_create_new_clothes)) },
                            leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                            trailingContent = {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { currentPage = InventoryCreateMenuPage.CLOTHES }
                                .testTag("inventory_new_clothes"),
                        )
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.inventory_create_new_body_parts)) },
                            leadingContent = { Icon(Icons.Filled.Face, contentDescription = null) },
                            trailingContent = {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { currentPage = InventoryCreateMenuPage.BODY_PARTS }
                                .testTag("inventory_new_body_parts"),
                        )
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.inventory_create_upload_local_asset)) },
                            leadingContent = { Icon(Icons.Filled.CloudUpload, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .audioClickable(role = Role.Button) { onUploadLocalAsset(folderId) }
                                .testTag("inventory_upload_asset"),
                        )
                    }

                    InventoryCreateMenuPage.CLOTHES -> {
                        clothingTypes.forEach { wearableType ->
                            SafeListItem(
                                headlineContent = { Text(stringResource(wearableType.labelRes())) },
                                leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .audioClickable(role = Role.Button) { onCreateWearable(folderId, wearableType) }
                                    .testTag("inventory_create_wearable_${wearableType.name.lowercase()}"),
                            )
                        }
                    }

                    InventoryCreateMenuPage.BODY_PARTS -> {
                        bodyPartTypes.forEach { wearableType ->
                            SafeListItem(
                                headlineContent = { Text(stringResource(wearableType.labelRes())) },
                                leadingContent = { Icon(Icons.Filled.Face, contentDescription = null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .audioClickable(role = Role.Button) { onCreateWearable(folderId, wearableType) }
                                    .testTag("inventory_create_wearable_${wearableType.name.lowercase()}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun InventoryFilterSheet(
    filterState: InventoryFilterState,
    selectedAssetTypes: Set<Int>,
    enabled: Boolean,
    onSelectAssetFilter: (InventoryAssetFilter) -> Unit,
    onToggleExtraAssetType: (AssetTypeFilterChip) -> Unit,
    onTogglePermissionFilter: (InventoryPermissionFilter) -> Unit,
    onToggleIncludeTrash: (Boolean) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val selection = remember(filterState, selectedAssetTypes) {
        InventoryChipFilterSelection(filterState = filterState, selectedAssetTypes = selectedAssetTypes)
    }
    val activeFilterCount = selection.activeFilterCount
    val assetChipItems = remember {
        listOf(
            InventoryAssetFilter.ALL to R.string.social_info_filter_all,
            InventoryAssetFilter.CLOTHING to R.string.inventory_filter_clothing,
            InventoryAssetFilter.OBJECTS to R.string.inventory_filter_objects,
            InventoryAssetFilter.LANDMARKS to R.string.inventory_filter_landmarks,
            InventoryAssetFilter.NOTECARDS to R.string.inventory_filter_notecards,
            InventoryAssetFilter.TEXTURES to R.string.inventory_filter_textures,
            InventoryAssetFilter.ANIMATIONS to R.string.inventory_filter_animations,
            InventoryAssetFilter.SETTINGS to R.string.inventory_filter_settings,
        )
    }
    val extraTypeChips = remember {
        InventoryActionLogic.ASSET_TYPE_FILTER_CHIPS.filter {
            it.assetType == InventoryActionLogic.ASSET_GESTURE ||
                it.assetType == InventoryActionLogic.ASSET_SCRIPT ||
                it.assetType == InventoryActionLogic.ASSET_SOUND
        }
    }
    val permChipItems = remember {
        listOf(
            InventoryPermissionFilter.TRANSFERABLE to R.string.inventory_filter_transfer,
            InventoryPermissionFilter.COPYABLE to R.string.inventory_filter_copy,
            InventoryPermissionFilter.MODIFIABLE to R.string.inventory_filter_modify,
        )
    }

    val filterSheetTitle = stringResource(R.string.commerce_grid_search_filters)
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        paneTitleText = filterSheetTitle,
        sheetState = sheetState,
        delegateHeaderFocus = true,
        modifier = Modifier.testTag("inventory_filter_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                val filterHeaderFocusRequester = LocalPanelHeaderFocusRequester.current
                Text(
                    text = filterSheetTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .weight(1f)
                        .then(
                            if (filterHeaderFocusRequester != null) {
                                Modifier.linkpointFocusableHeader(filterHeaderFocusRequester)
                            } else {
                                Modifier.linkpointHeading()
                            },
                        ),
                )
                ThemedButton(
                    onClick = onReset,
                    enabled = enabled && activeFilterCount > 0,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_filter_sheet_reset"),
                ) {
                    Text(stringResource(R.string.commerce_grid_search_reset_filters))
                }
                ThemedButton(
                    onClick = onDismiss,
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_filter_sheet_done"),
                ) {
                    Text(stringResource(R.string.theme_studio_color_picker_done))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                    Text(
                        text = stringResource(R.string.inventory_filter_section_category),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        assetChipItems.forEach { (assetFilter, labelRes) ->
                            val selected = filterState.assetFilter == assetFilter &&
                                (assetFilter != InventoryAssetFilter.ALL || selectedAssetTypes.isEmpty())
                            ThemedChip(
                                selected = selected,
                                enabled = enabled,
                                onClick = { onSelectAssetFilter(assetFilter) },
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
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                    Text(
                        text = stringResource(R.string.inventory_filter_section_more_types),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.inventory_filter_more_types_helper),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        extraTypeChips.forEach { chip ->
                            val selected = chip.assetType in selectedAssetTypes
                            ThemedChip(
                                selected = selected,
                                enabled = enabled,
                                onClick = { onToggleExtraAssetType(chip) },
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
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                    Text(
                        text = stringResource(R.string.inventory_filter_section_permissions),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        permChipItems.forEach { (permFilter, labelRes) ->
                            val selected = permFilter in filterState.permissionFilters
                            ThemedChip(
                                selected = selected,
                                enabled = enabled,
                                onClick = { onTogglePermissionFilter(permFilter) },
                                label = { Text(stringResource(labelRes)) },
                                leadingIcon = if (selected) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("inventory_perm_${permFilter.name.lowercase()}"),
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.inventory_filter_section_scope),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    ThemedSwitchRow(
                        title = stringResource(R.string.social_info_include_trash),
                        checked = filterState.includeTrash,
                        onCheckedChange = onToggleIncludeTrash,
                        enabled = enabled,
                        modifier = Modifier.testTag("inventory_filter_include_trash"),
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryActionSheetShareRow(
    inv: InventoryState,
    target: InventoryTarget,
    caps: InventoryActionCapabilities,
    rlvaAllowsShare: Boolean,
    onShare: (InventoryTarget) -> Unit,
) {
    val showShareRow = (target is InventoryTarget.Item && !inv.isLibraryItem(target.item)) ||
        caps.canShare ||
        (!rlvaAllowsShare && InventoryActionLogic.capabilitiesFor(inv, target, rlvaAllowsShare = true).canShare)
    if (!showShareRow) return
    val shareSubtitle = when {
        caps.canShare -> stringResource(R.string.inventory_action_share_subtitle)

        !rlvaAllowsShare -> stringResource(R.string.core_notice_rlva_share_restricted)

        target is InventoryTarget.Item && inv.isItemInTrash(target.item) ->
            stringResource(R.string.inventory_action_share_disabled_trash)

        target is InventoryTarget.Item && target.item.isLink ->
            stringResource(R.string.inventory_action_share_disabled_link)

        else -> stringResource(R.string.inventory_action_share_disabled_no_transfer)
    }
    SafeListItem(
        headlineContent = {
            Text(
                text = stringResource(R.string.inventory_action_share),
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        supportingContent = {
            Text(
                text = shareSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = {
            Icon(
                Icons.Filled.PersonAdd,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .themedEnabledState(caps.canShare)
            .audioClickable(enabled = caps.canShare, role = Role.Button) { onShare(target) }
            .testTag("inventory_sheet_share"),
    )
}

@Composable
private fun InventoryActionSheetLinkItems(
    caps: InventoryActionCapabilities,
    target: InventoryTarget,
    onFindOriginal: (InventoryItem) -> Unit,
    onFindAllLinks: (InventoryTarget) -> Unit,
    onReplaceLinks: (InventoryItem) -> Unit,
    onCleanupBrokenLinks: () -> Unit,
) {
    if (caps.canFindOriginal && target is InventoryTarget.Item) {
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.inventory_action_find_original)) },
            supportingContent = { Text(stringResource(R.string.inventory_action_find_original_subtitle)) },
            leadingContent = { Icon(Icons.Filled.MyLocation, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onFindOriginal(target.item) }
                .testTag("inventory_sheet_find_original"),
        )
    }

    if (caps.canFindAllLinks) {
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.inventory_action_find_all_links)) },
            supportingContent = { Text(stringResource(R.string.inventory_action_find_all_links_subtitle)) },
            leadingContent = { Icon(Icons.Filled.Link, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onFindAllLinks(target) }
                .testTag("inventory_sheet_find_all_links"),
        )
    }

    if (caps.canReplaceLinks && target is InventoryTarget.Item) {
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.inventory_action_replace_links)) },
            supportingContent = { Text(stringResource(R.string.inventory_action_replace_links_subtitle)) },
            leadingContent = { Icon(Icons.Filled.SwapHoriz, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onReplaceLinks(target.item) }
                .testTag("inventory_sheet_replace_links"),
        )
    }

    if (caps.canCleanupBrokenLinks) {
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.inventory_action_cleanup_broken_links)) },
            supportingContent = { Text(stringResource(R.string.inventory_action_cleanup_broken_links_subtitle)) },
            leadingContent = { Icon(Icons.Filled.LinkOff, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onCleanupBrokenLinks() }
                .testTag("inventory_sheet_cleanup_broken_links"),
        )
    }
}

@Composable
private fun InventoryWornWearableActions(
    itemName: String,
    wornEntry: WornWearable,
    isConnected: Boolean,
    isOutfitSwapBusy: Boolean,
    onEdit: () -> Unit,
    onTakeOff: () -> Unit,
) {
    val editLabel = stringResource(R.string.social_info_edit)
    val isMandatory = wornEntry.isMandatoryBodyPart
    val canTakeOff = InventoryActionLogic.canTakeOffWearable(
        isConnected = isConnected,
        isOutfitMutationBusy = isOutfitSwapBusy,
        isMandatory = isMandatory,
    )
    SafeListItem(
        headlineContent = { Text(editLabel) },
        leadingContent = {
            Icon(
                Icons.Filled.Edit,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(editLabel, itemName)
            }
            .audioClickable(role = Role.Button, onClick = onEdit)
            .testTag("inventory_sheet_edit_wearable"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.social_info_take_off)) },
        supportingContent = if (isMandatory) {
            { Text(stringResource(R.string.social_info_required_body_part_cannot_be)) }
        } else {
            { Text(stringResource(R.string.social_info_remove_from_layer, stringResource(wornEntry.wearableType.labelRes()))) }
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
            .alpha(InventoryActionLogic.outfitActionAlpha(canTakeOff))
            .audioClickable(enabled = canTakeOff, role = Role.Button, onClick = onTakeOff)
            .testTag("inventory_sheet_takeoff_item"),
    )
}

@Composable
private fun InventoryLinkedFolderOutfitActions(
    linkedFolder: InventoryFolder,
    isConnected: Boolean,
    isOutfitSwapBusy: Boolean,
    onWearFolderOutfit: (InventoryFolder, Boolean) -> Unit,
    onRemoveFolderOutfit: (InventoryFolder) -> Unit,
) {
    val canMutateOutfit = InventoryActionLogic.canMutateOutfit(
        isConnected = isConnected,
        isOutfitMutationBusy = isOutfitSwapBusy,
    )
    val rowAlpha = InventoryActionLogic.outfitActionAlpha(canMutateOutfit)
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.social_info_wear_add_outfit_items)) },
        supportingContent = { Text(stringResource(R.string.social_info_attach_wear_clothing_body_parts)) },
        leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .alpha(rowAlpha)
            .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onWearFolderOutfit(linkedFolder, true) }
            .testTag("inventory_sheet_wear_folder"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.social_info_add_to_outfit)) },
        supportingContent = { Text(stringResource(R.string.social_info_add_to_outfit_desc)) },
        leadingContent = { Icon(Icons.Filled.Layers, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .alpha(rowAlpha)
            .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onWearFolderOutfit(linkedFolder, false) }
            .testTag("inventory_sheet_add_folder"),
    )
    val removeLinkedFolderLabel = stringResource(R.string.social_info_remove_from_current_outfit)
    SafeListItem(
        headlineContent = { Text(removeLinkedFolderLabel) },
        supportingContent = { Text(stringResource(R.string.social_info_remove_from_current_outfit_desc)) },
        leadingContent = { Icon(Icons.Filled.RemoveCircleOutline, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .alpha(rowAlpha)
            .semantics(mergeDescendants = true) {
                contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(
                    removeLinkedFolderLabel,
                    linkedFolder.name,
                )
            }
            .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onRemoveFolderOutfit(linkedFolder) }
            .testTag("inventory_sheet_remove_folder"),
    )
}

@Composable
private fun InventoryActionFolderCreateRows(
    folderId: UUID,
    onNewNotecard: (UUID) -> Unit,
    onNewScript: (UUID) -> Unit,
    onNewClothes: (UUID) -> Unit,
    onNewBodyParts: (UUID) -> Unit,
) {
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.social_info_new_notecard_here)) },
        leadingContent = { Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button) { onNewNotecard(folderId) }
            .testTag("inventory_sheet_new_notecard"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.inventory_create_new_script)) },
        leadingContent = { Icon(Icons.Filled.Code, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button) { onNewScript(folderId) }
            .testTag("inventory_sheet_new_script"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.inventory_create_new_clothes)) },
        leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button) { onNewClothes(folderId) }
            .testTag("inventory_sheet_new_clothes"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.inventory_create_new_body_parts)) },
        leadingContent = { Icon(Icons.Filled.Face, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button) { onNewBodyParts(folderId) }
            .testTag("inventory_sheet_new_body_parts"),
    )
}

@Composable
private fun InventoryActionLandmarkRows(
    item: InventoryItem,
    inv: InventoryState,
    favoriteLandmarks: List<InventoryItem>,
    canUseItemActions: Boolean,
    onTeleport: () -> Unit,
    onAbout: () -> Unit,
    onShowOnMap: () -> Unit,
    onCopySlurl: () -> Unit,
    onToggleFavorite: (currentlyPinned: Boolean) -> Unit,
) {
    val isPinned = remember(item, favoriteLandmarks, inv) {
        PlacesUiLogic.isLandmarkPinned(item, favoriteLandmarks, inv)
    }
    val canToggleFavorite = remember(item, inv) {
        PlacesUiLogic.canToggleLandmarkFavorite(item, inv)
    }
    if (canUseItemActions) {
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.social_info_teleport_to_landmark_2)) },
            leadingContent = { Icon(Icons.Filled.Place, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button, onClick = onTeleport)
                .testTag("inventory_sheet_landmark_teleport"),
        )
    }
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.inventory_landmark_about_title)) },
        leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button, onClick = onAbout)
            .testTag("inventory_sheet_landmark_about"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.world_places_action_show_on_map)) },
        leadingContent = { Icon(Icons.Filled.Map, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button, onClick = onShowOnMap)
            .testTag("inventory_sheet_landmark_show_on_map"),
    )
    SafeListItem(
        headlineContent = { Text(stringResource(R.string.world_places_action_copy_slurl)) },
        leadingContent = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button, onClick = onCopySlurl)
            .testTag("inventory_sheet_landmark_copy_slurl"),
    )
    if (canUseItemActions && canToggleFavorite) {
        SafeListItem(
            headlineContent = {
                Text(
                    stringResource(
                        if (isPinned) {
                            R.string.inventory_landmark_unpin_from_favorites
                        } else {
                            R.string.world_map_bookmark_pin_to_favorites
                        },
                    ),
                )
            },
            leadingContent = {
                Icon(
                    imageVector = if (isPinned) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = null,
                    tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onToggleFavorite(isPinned) }
                .testTag("inventory_sheet_landmark_favorite"),
        )
    }
}

@Composable
private fun LandmarkSummaryRow(
    label: String,
    value: String,
    valueTestTag: String,
    tabularNumbers: Boolean = false,
    secondaryValueStyle: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = cs.onSurfaceVariant,
        )
        Text(
            text = value,
            style = when {
                secondaryValueStyle -> MaterialTheme.typography.bodySmall
                tabularNumbers -> MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
                else -> MaterialTheme.typography.bodyMedium
            },
            color = if (secondaryValueStyle) cs.onSurfaceVariant else cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f)
                .testTag(valueTestTag),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventoryLandmarkInspectorSheet(
    landmark: InventoryItem,
    inv: InventoryState,
    host: ViewerHost,
    onDismiss: () -> Unit,
    onNotice: (String) -> Unit = {},
    fetchLandmarkAssetOverride: (suspend (UUID) -> app.linkpoint.core.tools.LandmarkAssetData?)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val clipboard = LocalClipboard.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    val favoriteLandmarks by host.session.favoriteLandmarks.collectAsState()
    val resolvedLandmarks by host.session.resolvedLandmarks.collectAsState()
    val mapBlocks by host.session.mapBlocks.collectAsState()
    val currentRegion by host.session.region.collectAsState()

    val resolvedItem = remember(inv, landmark) { inv.resolveItem(landmark) }
    val assetId = resolvedItem.assetId ?: landmark.assetId
    val canToggleFavorite = remember(landmark, inv) {
        PlacesUiLogic.canToggleLandmarkFavorite(landmark, inv)
    }
    val isPinned = remember(landmark, favoriteLandmarks, inv) {
        PlacesUiLogic.isLandmarkPinned(landmark, favoriteLandmarks, inv)
    }
    val cachedNow = remember(landmark, inv, resolvedLandmarks) {
        PlacesUiLogic.resolveCachedLandmarkDestination(landmark, inv, resolvedLandmarks)
    }

    var resolvedDestination by remember(landmark.id, assetId) { mutableStateOf(cachedNow) }
    var isResolving by remember(landmark.id, assetId) { mutableStateOf(cachedNow == null) }
    var copiedSlurl by remember(landmark.id, assetId) { mutableStateOf(false) }

    val effectiveResolved = resolvedDestination ?: cachedNow
    val slurlCopiedMsg = stringResource(R.string.world_places_slurl_copied)
    val unknownPlaceholder = "—"

    LaunchedEffect(landmark.id, assetId) {
        if (cachedNow != null) {
            resolvedDestination = cachedNow
            isResolving = false
            return@LaunchedEffect
        }
        isResolving = true
        try {
            resolvedDestination = PlacesUiLogic.resolveLandmarkDestination(
                item = landmark,
                inv = inv,
                resolvedLandmarks = resolvedLandmarks,
                mapBlocks = mapBlocks,
                currentRegion = currentRegion,
                fetchLandmarkAsset = fetchLandmarkAssetOverride ?: host.session::fetchLandmarkAsset,
            )
        } finally {
            isResolving = false
        }
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.inventory_landmark_about_title),
        scrollableBody = true,
        modifier = Modifier.testTag("inventory_landmark_confirm_dialog"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        ) {
            // 1. Landmark Title & Description
            Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(20.dp),
                    )
                    Text(
                        text = landmark.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (landmark.description.isNotBlank()) {
                    Text(
                        text = landmark.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 30.dp),
                    )
                }
            }

            // 2. Destination Summary Card
            Surface(
                shape = look.cardShape,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (isResolving) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                                .testTag("inventory_landmark_inspector_loading"),
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CrystalLoader(
                                size = 16.dp,
                                variant = CrystalLoaderVariant.Inline,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(R.string.world_map_landmarks_resolving),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                    }
                    LandmarkSummaryRow(
                        label = stringResource(R.string.world_area_search_range_region),
                        value = effectiveResolved?.destination?.region ?: unknownPlaceholder,
                        valueTestTag = "inventory_landmark_inspector_region",
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                    LandmarkSummaryRow(
                        label = stringResource(R.string.inventory_landmark_coordinates_label),
                        value = effectiveResolved?.destination?.let { "${it.x}, ${it.y}, ${it.z}" }
                            ?: unknownPlaceholder,
                        valueTestTag = "inventory_landmark_inspector_coordinates",
                        tabularNumbers = true,
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                    LandmarkSummaryRow(
                        label = stringResource(R.string.qr_summary_slurl),
                        value = effectiveResolved?.slurl ?: unknownPlaceholder,
                        valueTestTag = "inventory_landmark_inspector_slurl",
                        secondaryValueStyle = true,
                    )
                }
            }

            if (assetId == null) {
                Text(
                    text = stringResource(R.string.social_info_landmark_no_destination_asset),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier.testTag("inventory_landmark_inspector_no_asset"),
                )
            } else if (!isResolving && effectiveResolved == null) {
                Text(
                    text = stringResource(R.string.world_places_landmark_unresolved),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("inventory_landmark_inspector_unresolved"),
                )
            }

            // 3. Primary Full-width Teleport Button
            ThemedButton(
                onClick = {
                    onDismiss()
                    if (assetId != null) {
                        host.session.teleportToLandmark(assetId, landmark.name)
                    }
                },
                enabled = assetId != null,
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("inventory_landmark_inspector_teleport"),
            ) {
                Icon(
                    imageVector = Icons.Filled.NearMe,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.social_info_teleport))
            }

            // 4. Secondary Outlined Action Buttons
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                ThemedButton(
                    onClick = {
                        val dest = effectiveResolved?.destination ?: return@ThemedButton
                        onDismiss()
                        host.openLocationOnMap(dest)
                    },
                    enabled = effectiveResolved != null,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_landmark_inspector_show_on_map"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Map,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(stringResource(R.string.world_places_action_show_on_map))
                    }
                }

                ThemedButton(
                    onClick = {
                        val slurl = effectiveResolved?.slurl ?: return@ThemedButton
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipData.newPlainText("SLurl", slurl).toClipEntry(),
                            )
                        }
                        copiedSlurl = true
                        onNotice(slurlCopiedMsg)
                    },
                    enabled = effectiveResolved != null,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("inventory_landmark_inspector_copy_slurl"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            stringResource(
                                if (copiedSlurl) {
                                    R.string.inventory_landmark_slurl_copied_label
                                } else {
                                    R.string.world_places_action_copy_slurl
                                },
                            ),
                        )
                    }
                }

                if (canToggleFavorite) {
                    ThemedButton(
                        onClick = {
                            if (isPinned) {
                                host.session.unpinLandmarkFromFavorites(landmark.id)
                                onNotice(ctx.getString(R.string.inventory_landmark_unpinned_notice, landmark.name))
                            } else {
                                host.session.pinLandmarkToFavorites(landmark.id)
                                onNotice(ctx.getString(R.string.inventory_landmark_pinned_notice, landmark.name))
                            }
                        },
                        enabled = isConnected,
                        variant = ThemedButtonVariant.OUTLINED,
                        checked = isPinned,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("inventory_landmark_inspector_favorite"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
                        ) {
                            Icon(
                                imageVector = if (isPinned) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                contentDescription = null,
                                tint = if (isPinned) cs.primary else cs.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                stringResource(
                                    if (isPinned) {
                                        R.string.inventory_landmark_unpin_from_favorites
                                    } else {
                                        R.string.world_map_bookmark_pin_to_favorites
                                    },
                                ),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun InventoryActionSheetWornBadge(layerLabel: String) {
    Surface(
        shape = LocalLinkpointLook.current.badgeShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .padding(top = 6.dp)
            .testTag("inventory_sheet_worn_badge"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(MaterialTheme.colorScheme.primary, LocalLinkpointLook.current.badgeShape),
            )
            Text(
                text = stringResource(R.string.social_info_currently_worn_on_layer, layerLabel),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InventoryActionBottomSheet(
    target: InventoryTarget,
    inv: InventoryState,
    host: ViewerHost,
    onDismiss: () -> Unit,
    onPrimaryLandmarkTeleport: (InventoryItem) -> Unit,
    onAboutLandmark: (InventoryItem) -> Unit = {},
    onShowLandmarkOnMap: (InventoryItem) -> Unit = {},
    onCopyLandmarkSlurl: (InventoryItem) -> Unit = {},
    onToggleLandmarkFavorite: (InventoryItem, Boolean) -> Unit = { _, _ -> },
    onPrimaryReadNotecard: (InventoryItem) -> Unit,
    onPreviewTexture: (InventoryItem) -> Unit,
    onPreviewMedia: (InventoryItem) -> Unit = {},
    onEditNotecard: (InventoryItem) -> Unit,
    onOpenScript: (InventoryItem) -> Unit = {},
    onEditGesture: (InventoryItem) -> Unit = {},
    onNewNotecard: (UUID) -> Unit,
    onNewScript: (UUID) -> Unit = {},
    onNewClothes: (UUID) -> Unit = {},
    onNewBodyParts: (UUID) -> Unit = {},
    onWearFolderOutfit: (InventoryFolder, Boolean) -> Unit,
    onRemoveFolderOutfit: (InventoryFolder) -> Unit = {},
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
    onCopyToClipboard: (InventoryItem) -> Unit = {},
    onPasteIntoFolder: (InventoryFolder) -> Unit = {},
    onPasteLinkIntoFolder: (InventoryFolder) -> Unit = {},
    onShare: (InventoryTarget) -> Unit,
    onFindOriginal: (InventoryItem) -> Unit = {},
    onFindAllLinks: (InventoryTarget) -> Unit = {},
    onReplaceLinks: (InventoryItem) -> Unit = {},
    onCleanupBrokenLinks: () -> Unit = {},
    onProperties: (InventoryItem) -> Unit,
    onCreateLink: (InventoryItem) -> Unit,
    onRestoreFromTrash: (InventoryTarget) -> Unit,
    onMoveToTrash: (InventoryTarget) -> Unit,
    onDeletePermanentlyRequest: (InventoryTarget) -> Unit,
    onEmptyTrashRequest: () -> Unit,
    onEmptyLostAndFoundRequest: () -> Unit = {},
    onApplySettingsLocally: (InventoryItem) -> Unit = {},
    onApplySettingsToParcelRequest: (InventoryItem) -> Unit = {},
    onOpenSettingsInEepEditor: (InventoryItem) -> Unit = {},
    onUseSharedEnvironment: () -> Unit = {},
    onChangeThumbnail: ((InventoryTarget) -> Unit)? = null,
    aisThumbnailSupportedOverride: Boolean? = null,
) {
    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    val sceneStructuralRevision by host.session.scene.structuralRevision.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val activeGestures by host.session.activeGestures.collectAsState()
    val favoriteLandmarks by host.session.favoriteLandmarks.collectAsState()
    val parcel by host.session.parcel.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val unpackProgress by host.unpackProgress.collectAsState()
    val unpackRunning = unpackProgress is UnpackProgressState.Working
    val activeOutfitOperationFolderId by host.session.activeOutfitOperationFolderId.collectAsState()
    val isSessionOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val isOutfitSwapBusy = InventoryActionLogic.isOutfitMutationBusy(isSessionOutfitMutationBusy, activeOutfitOperationFolderId)
    val canMutateOutfit = InventoryActionLogic.canMutateOutfit(isConnected, isOutfitSwapBusy)
    val outfitMutationAlpha = InventoryActionLogic.outfitActionAlpha(canMutateOutfit)
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val envLockedByRlva = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canSetEnvironment()
    }
    val rlvaAllowsRez = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canRez()
    }
    val rlvaAllowsShare = remember(rlvaEnabled, rlvaRestrictions) {
        !rlvaEnabled || host.session.rlva.canShareWithAnyResident()
    }
    val caps = remember(inv, target, rlvaAllowsRez, rlvaAllowsShare) {
        InventoryActionLogic.capabilitiesFor(
            state = inv,
            target = target,
            rlvaAllowsRez = rlvaAllowsRez,
            rlvaAllowsShare = rlvaAllowsShare,
        )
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

            InventoryActionLogic.ASSET_SCRIPT -> Icons.Filled.Code

            InventoryActionLogic.ASSET_SOUND -> Icons.AutoMirrored.Filled.VolumeUp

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

    val sheetCtx = LocalContext.current
    fun routeOutfitOutcome(
        result: OutfitActionResult,
        fallbackErrorMessage: String? = null,
        successMessage: (OutfitActionResult.Success) -> String,
    ) = InventoryActionLogic.dispatchOutfitActionOutcome(
        InventoryActionLogic.formatOutfitActionOutcome(sheetCtx, result, fallbackErrorMessage, successMessage),
        onOutfitNotice,
        onOutfitError,
    )
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        paneTitleText = target.name,
        sheetState = sheetState,
        delegateHeaderFocus = true,
        modifier = Modifier.testTag("inventory_action_bottom_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            InventoryActionSheetHeader(
                host = host,
                inv = inv,
                target = target,
                caps = caps,
                headerIcon = headerIcon,
                isHighlighted = wornHeaderEntry != null || isAttachedItem || isActiveGesture,
                wornWearableType = wornHeaderEntry?.wearableType,
                onDismiss = onDismiss,
            )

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
                if (target is InventoryTarget.Folder) {
                    val canWearFolder = InventoryActionLogic.canWearFolder(inv, target.folder)
                    if (canWearFolder) {
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.social_info_wear_add_outfit_items)) },
                            supportingContent = { Text(stringResource(R.string.social_info_attach_wear_clothing_body_parts)) },
                            leadingContent = { Icon(Icons.Filled.Checkroom, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .alpha(outfitMutationAlpha)
                                .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onWearFolderOutfit(target.folder, true) }
                                .testTag("inventory_sheet_wear_folder"),
                        )
                        SafeListItem(
                            headlineContent = { Text(stringResource(R.string.social_info_add_to_outfit)) },
                            supportingContent = { Text(stringResource(R.string.social_info_add_to_outfit_desc)) },
                            leadingContent = { Icon(Icons.Filled.Layers, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .alpha(outfitMutationAlpha)
                                .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onWearFolderOutfit(target.folder, false) }
                                .testTag("inventory_sheet_add_folder"),
                        )
                        val removeFolderLabel = stringResource(R.string.social_info_remove_from_current_outfit)
                        SafeListItem(
                            headlineContent = { Text(removeFolderLabel) },
                            supportingContent = { Text(stringResource(R.string.social_info_remove_from_current_outfit_desc)) },
                            leadingContent = { Icon(Icons.Filled.RemoveCircleOutline, contentDescription = null) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .alpha(outfitMutationAlpha)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = AccessibleControlsDefaults.formatEntityActionLabel(
                                        removeFolderLabel,
                                        target.folder.name,
                                    )
                                }
                                .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onRemoveFolderOutfit(target.folder) }
                                .testTag("inventory_sheet_remove_folder"),
                        )
                    }
                    if (caps.canCreateSubfolder) {
                        InventoryActionFolderCreateRows(
                            folderId = target.folder.id,
                            onNewNotecard = onNewNotecard,
                            onNewScript = onNewScript,
                            onNewClothes = onNewClothes,
                            onNewBodyParts = onNewBodyParts,
                        )
                    }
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
                                    .audioClickable(role = Role.Button) { onPreviewTexture(resolved) }
                                    .testTag("inventory_sheet_preview_texture"),
                            )
                        }

                        InventoryActionLogic.ASSET_LANDMARK -> {
                            InventoryActionLandmarkRows(
                                item = resolved,
                                inv = inv,
                                favoriteLandmarks = favoriteLandmarks,
                                canUseItemActions = caps.canUseItemActions,
                                onTeleport = { onPrimaryLandmarkTeleport(resolved) },
                                onAbout = { onAboutLandmark(resolved) },
                                onShowOnMap = { onShowLandmarkOnMap(resolved) },
                                onCopySlurl = { onCopyLandmarkSlurl(resolved) },
                                onToggleFavorite = { pinned -> onToggleLandmarkFavorite(resolved, pinned) },
                            )
                        }

                        InventoryActionLogic.ASSET_NOTECARD -> {
                            SafeListItem(
                                headlineContent = { Text(stringResource(R.string.social_info_read_notecard)) },
                                leadingContent = { Icon(Icons.Filled.Description, contentDescription = null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .audioClickable(role = Role.Button) { onPrimaryReadNotecard(resolved) },
                            )
                            if (caps.canUseItemActions && InventoryActionLogic.canEditInventoryItem(inv, item)) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_edit_notecard)) },
                                    leadingContent = { Icon(Icons.Filled.EditNote, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) { onEditNotecard(resolved) }
                                        .testTag("inventory_sheet_edit_notecard"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_SCRIPT -> {
                            val isReadOnlyScript = !caps.canUseItemActions || !InventoryActionLogic.canEditInventoryItem(inv, item)
                            SafeListItem(
                                headlineContent = {
                                    Text(
                                        stringResource(
                                            if (isReadOnlyScript) {
                                                R.string.inventory_sheet_view_script
                                            } else {
                                                R.string.inventory_sheet_edit_script
                                            },
                                        ),
                                    )
                                },
                                leadingContent = { Icon(Icons.Filled.Code, contentDescription = null) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .audioClickable(role = Role.Button) { onOpenScript(item) }
                                    .testTag(
                                        if (isReadOnlyScript) {
                                            "inventory_sheet_view_script"
                                        } else {
                                            "inventory_sheet_edit_script"
                                        },
                                    ),
                            )
                        }

                        InventoryActionLogic.ASSET_OBJECT,
                        InventoryActionLogic.ASSET_MESH,
                        -> {
                            if (caps.canUseItemActions) {
                                val attachFailedMsg = stringResource(R.string.inventory_attach_failed, LocaleFormatters.isolateBidi(item.name))
                                val rezEnabled = caps.canRez
                                SafeListItem(
                                    headlineContent = {
                                        Text(
                                            text = stringResource(R.string.world_inventory_rez_in_world),
                                            modifier = Modifier.testTag("inventory_sheet_rez_in_world"),
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            if (!rlvaAllowsRez) {
                                                stringResource(R.string.core_notice_rlva_rez_restricted)
                                            } else {
                                                stringResource(R.string.world_inventory_rez_in_world_desc)
                                            },
                                        )
                                    },
                                    leadingContent = { Icon(Icons.Filled.AddBox, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .themedEnabledState(rezEnabled)
                                        .audioClickable(enabled = rezEnabled, role = Role.Button) { onRezItem(item) }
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
                                        .alpha(outfitMutationAlpha)
                                        .audioClickable(enabled = canMutateOutfit, role = Role.Button) {
                                            onDismiss()
                                            val isLibraryItem = inv.isLibraryItem(resolved)
                                            val res = host.session.attachInventoryItemResult(item, attachmentPt = 0, add = true)
                                            routeOutfitOutcome(res, attachFailedMsg) { ok ->
                                                formatInventorySheetDetail(sheetCtx, ok.detail, isLibraryItem, R.string.social_info_notice_added_item, item.name)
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
                                        .alpha(outfitMutationAlpha)
                                        .audioClickable(enabled = canMutateOutfit, role = Role.Button) {
                                            onDismiss()
                                            val isLibraryItem = inv.isLibraryItem(resolved)
                                            val res = host.session.attachInventoryItemResult(item, attachmentPt = 0, add = false)
                                            routeOutfitOutcome(res, attachFailedMsg) { ok ->
                                                formatInventorySheetDetail(sheetCtx, ok.detail, isLibraryItem, R.string.social_info_notice_attached_item, item.name)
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
                                        .alpha(outfitMutationAlpha)
                                        .audioClickable(enabled = canMutateOutfit, role = Role.Button) { onOpenAttachmentPicker(item) }
                                        .testTag("inventory_sheet_attach_slot"),
                                )
                            }
                            if (isAttachedItem) {
                                val liveAttachedObj = remember(targetId, item.id, sceneStructuralRevision) {
                                    host.session.scene.findByAttachItemId(targetId)
                                        ?: if (item.id != targetId) {
                                            host.session.scene.findByAttachItemId(item.id)
                                        } else {
                                            null
                                        }
                                }
                                val canActOnLiveAttachment = isConnected && !isOutfitSwapBusy && liveAttachedObj != null
                                val touchLabel = stringResource(R.string.outfits_worn_attachment_touch)
                                val editLabel = stringResource(R.string.outfits_worn_attachment_edit)
                                val sceneUnavailableText =
                                    stringResource(R.string.outfits_worn_attachment_scene_unavailable)
                                SafeListItem(
                                    headlineContent = { Text(touchLabel) },
                                    supportingContent = {
                                        Text(
                                            if (liveAttachedObj != null) {
                                                stringResource(R.string.outfits_worn_attachment_touch_desc)
                                            } else {
                                                sceneUnavailableText
                                            },
                                        )
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.TouchApp,
                                            contentDescription = null,
                                            tint = if (canActOnLiveAttachment) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .alpha(if (canActOnLiveAttachment) 1f else 0.5f)
                                        .semantics(mergeDescendants = true) {
                                            contentDescription =
                                                AccessibleControlsDefaults.formatEntityActionLabel(touchLabel, item.name)
                                        }
                                        .audioClickable(enabled = canActOnLiveAttachment, role = Role.Button) {
                                            val obj = liveAttachedObj ?: return@audioClickable
                                            onDismiss()
                                            val touched = try {
                                                host.session.touchObject(
                                                    localId = obj.localId,
                                                    faceIndex = 0,
                                                    position = Vec3.ZERO,
                                                    uv = Vec3.ZERO,
                                                    st = Vec3.ZERO,
                                                )
                                            } catch (e: kotlinx.coroutines.CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                false
                                            }
                                            if (touched) {
                                                onOutfitNotice(
                                                    sheetCtx.getString(R.string.outfits_worn_attachment_touched, LocaleFormatters.isolateBidi(item.name)),
                                                )
                                            } else {
                                                onOutfitError(
                                                    sheetCtx.getString(
                                                        R.string.outfits_worn_attachment_touch_failed,
                                                        LocaleFormatters.isolateBidi(item.name),
                                                    ),
                                                )
                                            }
                                        }
                                        .testTag("inventory_sheet_touch_item"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(editLabel) },
                                    supportingContent = {
                                        Text(
                                            if (liveAttachedObj != null) {
                                                stringResource(R.string.outfits_worn_attachment_edit_desc)
                                            } else {
                                                sceneUnavailableText
                                            },
                                        )
                                    },
                                    leadingContent = {
                                        Icon(
                                            Icons.Filled.Tune,
                                            contentDescription = null,
                                            tint = if (canActOnLiveAttachment) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .alpha(if (canActOnLiveAttachment) 1f else 0.5f)
                                        .semantics(mergeDescendants = true) {
                                            contentDescription =
                                                AccessibleControlsDefaults.formatEntityActionLabel(editLabel, item.name)
                                        }
                                        .audioClickable(enabled = canActOnLiveAttachment, role = Role.Button) {
                                            val obj = liveAttachedObj ?: return@audioClickable
                                            onDismiss()
                                            host.requestBuildStudioEdit(obj.localId, BuildStudioTab.OBJECT)
                                        }
                                        .testTag("inventory_sheet_edit_item"),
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
                                        .alpha(outfitMutationAlpha)
                                        .audioClickable(enabled = canMutateOutfit, role = Role.Button) {
                                            onDismiss()
                                            val pointName = host.session.resolveAttachmentPointName(targetId).orEmpty()
                                            routeOutfitOutcome(host.session.detachInventoryItemResult(targetId, pointName)) { "Detached ${item.name}." }
                                        }
                                        .testTag("inventory_sheet_detach_item"),
                                )
                            }
                            if (caps.canUseItemActions && inv.effectiveAssetType(item) == InventoryActionLogic.ASSET_OBJECT) {
                                val workingUnpack = unpackProgress as? UnpackProgressState.Working
                                val unpackEnabled = !unpackRunning && caps.canRez
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_unpack_box_rez_copy_contents)) },
                                    supportingContent = {
                                        Text(
                                            if (!rlvaAllowsRez) {
                                                stringResource(R.string.core_notice_rlva_rez_restricted)
                                            } else {
                                                workingUnpack?.stepLabel?.asString()
                                                    ?: stringResource(R.string.social_info_rezzes_box_copies_contents_into)
                                            },
                                        )
                                    },
                                    leadingContent = { Icon(Icons.Filled.Unarchive, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .alpha(if (unpackEnabled) 1f else 0.5f)
                                        .audioClickable(enabled = unpackEnabled, role = Role.Button) { onUnpackBox(resolved) }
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
                                        Text(
                                            if (wt != null) {
                                                stringResource(R.string.social_info_wear_replace_slot, stringResource(wt.labelRes()))
                                            } else {
                                                stringResource(R.string.social_info_wear)
                                            },
                                        )
                                    },
                                    supportingContent = wt?.let { slot ->
                                        { Text(stringResource(R.string.social_info_updates_wearable_layer_outfit, stringResource(slot.labelRes()))) }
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
                                        .alpha(outfitMutationAlpha)
                                        .audioClickable(enabled = canMutateOutfit, role = Role.Button) {
                                            onDismiss()
                                            val isLibraryItem = inv.isLibraryItem(resolved)
                                            routeOutfitOutcome(host.session.wearItemResult(item, replace = true)) { ok ->
                                                formatInventorySheetDetail(sheetCtx, ok.detail, isLibraryItem, R.string.world_drop_wearing_item, item.name)
                                            }
                                        }
                                        .testTag("inventory_sheet_wear_item"),
                                )
                                if (wt == null || wt.isStackable) {
                                    SafeListItem(
                                        headlineContent = { Text(stringResource(R.string.social_info_add_layer)) },
                                        supportingContent = wt?.let { slot ->
                                            { Text(stringResource(R.string.social_info_wear_on_top_of_layers, stringResource(slot.labelRes()))) }
                                        },
                                        leadingContent = { Icon(Icons.Filled.Layers, contentDescription = null) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .alpha(outfitMutationAlpha)
                                            .audioClickable(enabled = canMutateOutfit, role = Role.Button) {
                                                onDismiss()
                                                val isLibraryItem = inv.isLibraryItem(resolved)
                                                routeOutfitOutcome(host.session.wearItemResult(item, replace = false)) { ok ->
                                                    formatInventorySheetDetail(sheetCtx, ok.detail, isLibraryItem, R.string.social_info_notice_added_item, item.name)
                                                }
                                            }
                                            .testTag("inventory_sheet_add_layer"),
                                    )
                                }
                            }
                            if (wornEntry != null) {
                                val takeOffFailedMsg = stringResource(R.string.inventory_takeoff_failed, LocaleFormatters.isolateBidi(item.name))
                                InventoryWornWearableActions(
                                    itemName = item.name,
                                    wornEntry = wornEntry,
                                    isConnected = isConnected,
                                    isOutfitSwapBusy = isOutfitSwapBusy,
                                    onEdit = {
                                        onDismiss()
                                        host.requestWearableEdit(wornEntry.wearableType, wornEntry.itemId)
                                    },
                                    onTakeOff = {
                                        onDismiss()
                                        routeOutfitOutcome(host.session.takeOffWearableItemResult(wornEntry.itemId), takeOffFailedMsg) {
                                            "Took off ${item.name}."
                                        }
                                    },
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_LINK_FOLDER -> {
                            val linkedFolder = inv.resolveLinkedFolderId(item)?.let { inv.folders[it] }
                            if (
                                caps.canUseItemActions &&
                                linkedFolder != null &&
                                InventoryActionLogic.canWearFolder(inv, linkedFolder)
                            ) {
                                InventoryLinkedFolderOutfitActions(
                                    linkedFolder = linkedFolder,
                                    isConnected = isConnected,
                                    isOutfitSwapBusy = isOutfitSwapBusy,
                                    onWearFolderOutfit = onWearFolderOutfit,
                                    onRemoveFolderOutfit = onRemoveFolderOutfit,
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_SOUND -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.inventory_preview_sound_action)) },
                                    supportingContent = { Text(stringResource(R.string.inventory_preview_sound_action_desc)) },
                                    leadingContent = { Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) { onPreviewMedia(item) }
                                        .testTag("inventory_sheet_preview_sound"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_ANIMATION -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.inventory_preview_animation_action)) },
                                    supportingContent = { Text(stringResource(R.string.inventory_preview_animation_action_desc)) },
                                    leadingContent = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) { onPreviewMedia(item) }
                                        .testTag("inventory_sheet_preview_animation"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_add_to_client_side_ao)) },
                                    supportingContent = { Text(stringResource(R.string.social_info_assign_to_stand_walk_run)) },
                                    leadingContent = { Icon(Icons.Filled.Animation, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) { onAddAnimationToAo(resolved) }
                                        .testTag("inventory_sheet_add_to_ao"),
                                )
                            }
                        }

                        InventoryActionLogic.ASSET_GESTURE -> {
                            if (caps.canUseItemActions) {
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_edit_gesture)) },
                                    supportingContent = {
                                        Text(
                                            if (inv.isLibraryItem(resolved) || !resolved.canModify) {
                                                stringResource(R.string.social_info_edit_gesture_readonly_desc)
                                            } else {
                                                stringResource(R.string.social_info_edit_gesture_desc)
                                            },
                                        )
                                    },
                                    leadingContent = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) { onEditGesture(resolved) }
                                        .testTag("inventory_sheet_edit_gesture"),
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_play_gesture)) },
                                    leadingContent = { Icon(Icons.Filled.Animation, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) {
                                            onDismiss()
                                            runCatching { host.session.playGestureItem(resolved) }
                                                .onFailure { onOutfitNotice(it.toUserFacingError(sheetCtx, fallbackResId = R.string.core_error_offline)) }
                                        },
                                )
                                SafeListItem(
                                    headlineContent = { Text(stringResource(R.string.social_info_activate_gesture)) },
                                    leadingContent = { Icon(Icons.Filled.AddCircleOutline, contentDescription = null) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .audioClickable(role = Role.Button) {
                                            onDismiss()
                                            runCatching { host.session.activateGesture(resolved) }
                                                .onFailure { onOutfitNotice(it.toUserFacingError(sheetCtx, fallbackResId = R.string.core_error_offline)) }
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
                                        .audioClickable(role = Role.Button) {
                                            onDismiss()
                                            runCatching { host.session.deactivateGesture(targetId) }
                                                .onFailure { onOutfitNotice(it.toUserFacingError(sheetCtx, fallbackResId = R.string.core_error_offline)) }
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
                                        .audioClickable(enabled = !envLockedByRlva, role = Role.Button) {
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
                                            .audioClickable(role = Role.Button) {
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
                                        .audioClickable(enabled = !envLockedByRlva, role = Role.Button) {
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
                                        .audioClickable(enabled = !envLockedByRlva, role = Role.Button) {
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

                // Share action (enabled for transferable items & user folders; disabled with explanation when blocked)
                InventoryActionSheetShareRow(
                    inv = inv,
                    target = target,
                    caps = caps,
                    rlvaAllowsShare = rlvaAllowsShare,
                    onShare = onShare,
                )

                InventoryActionSheetLinkItems(
                    caps = caps,
                    target = target,
                    onFindOriginal = onFindOriginal,
                    onFindAllLinks = onFindAllLinks,
                    onReplaceLinks = onReplaceLinks,
                    onCleanupBrokenLinks = onCleanupBrokenLinks,
                )

                if (caps.canViewProperties && target is InventoryTarget.Item) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.inventory_action_properties)) },
                        supportingContent = { Text(stringResource(R.string.inventory_action_properties_subtitle)) },
                        leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .audioClickable(role = Role.Button) { onProperties(target.item) }
                            .testTag("inventory_sheet_properties"),
                    )
                }

                InventoryChangeThumbnailActionRow(
                    host = host,
                    inv = inv,
                    target = target,
                    onChangeThumbnail = onChangeThumbnail,
                    aisThumbnailSupportedOverride = aisThumbnailSupportedOverride,
                )

                if (caps.canCopy && target is InventoryTarget.Item) {
                    InventoryCopyToFolderActionRow(
                        isLibraryItem = inv.isLibraryItem(target.item),
                        onClick = { onCopy(target.item) },
                    )
                }

                if (caps.canCreateLink && target is InventoryTarget.Item) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_create_link)) },
                        leadingContent = { Icon(Icons.Filled.Link, contentDescription = null) },
                        modifier = Modifier
                            .audioClickable(role = Role.Button) { onCreateLink(target.item) }
                            .testTag("inventory_sheet_create_link"),
                    )
                }

                InventoryClipboardActionSection(
                    host = host,
                    inv = inv,
                    target = target,
                    onCopyToClipboard = onCopyToClipboard,
                    onPasteIntoFolder = onPasteIntoFolder,
                    onPasteLinkIntoFolder = onPasteLinkIntoFolder,
                )

                if (caps.canRestoreFromTrash) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_restore_from_trash)) },
                        leadingContent = { Icon(Icons.Filled.RestoreFromTrash, contentDescription = null) },
                        modifier = Modifier
                            .audioClickable(role = Role.Button) { onRestoreFromTrash(target) }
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
                        modifier = Modifier.audioClickable(role = Role.Button) { onCreateSubfolder(parentForNew) },
                    )
                }

                if (caps.canRename) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_rename)) },
                        leadingContent = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        modifier = Modifier.audioClickable(role = Role.Button) { onRename(target) },
                    )
                }

                if (caps.canMove) {
                    SafeListItem(
                        headlineContent = { Text(stringResource(R.string.social_info_move_to_folder)) },
                        leadingContent = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                        modifier = Modifier.audioClickable(role = Role.Button) { onMove(target) },
                    )
                }

                InventoryActionSheetDestructiveActions(
                    caps = caps,
                    target = target,
                    onMoveToTrash = onMoveToTrash,
                    onDeletePermanentlyRequest = onDeletePermanentlyRequest,
                    onEmptyTrashRequest = onEmptyTrashRequest,
                    onEmptyLostAndFoundRequest = onEmptyLostAndFoundRequest,
                )
            }
        }
    }
}

@Composable
private fun InventoryActionSheetHeader(
    host: ViewerHost,
    inv: InventoryState,
    target: InventoryTarget,
    caps: InventoryActionCapabilities,
    headerIcon: ImageVector,
    isHighlighted: Boolean,
    wornWearableType: WearableType?,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
    ) {
        InventoryActionSheetHeaderThumbnail(
            host = host,
            inv = inv,
            target = target,
            headerIcon = headerIcon,
            isHighlighted = isHighlighted,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val actionHeaderFocusRequester = LocalPanelHeaderFocusRequester.current
            Text(
                text = target.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (actionHeaderFocusRequester != null) {
                    Modifier.linkpointFocusableHeader(actionHeaderFocusRequester)
                } else {
                    Modifier.linkpointHeading()
                },
            )
            val meta = when (target) {
                is InventoryTarget.Folder -> {
                    if (inv.isLibraryFolder(target.folder.id)) {
                        "Library (read-only) · ${inv.folderBreadcrumb(target.folder.id)}"
                    } else if (caps.isProtectedSystemFolder) {
                        "System folder · ${inv.folderBreadcrumb(target.folder.id)}"
                    } else {
                        "Folder · ${inv.folderBreadcrumb(target.folder.id)}"
                    }
                }

                is InventoryTarget.Item -> {
                    val resolvedItem = inv.resolveItem(target.item)
                    val wt = wornWearableType ?: inv.resolveWearableType(target.item)
                    val typeLabel = InventoryActionLogic.assetTypeLabel(inv, target.item)
                    val permLabel = InventoryActionLogic.permissionSummary(resolvedItem)
                    if (wt != null) {
                        "$typeLabel · ${stringResource(wt.labelRes())} · $permLabel"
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
            if (wornWearableType != null) {
                InventoryActionSheetWornBadge(stringResource(wornWearableType.labelRes()))
            }
        }
        ThemedIconButton(
            onClick = onDismiss,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("inventory_action_sheet_close"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.inventory_action_sheet_close_cd, LocaleFormatters.isolateBidi(target.name)),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InventoryActionSheetDestructiveActions(
    caps: InventoryActionCapabilities,
    target: InventoryTarget,
    onMoveToTrash: (InventoryTarget) -> Unit,
    onDeletePermanentlyRequest: (InventoryTarget) -> Unit,
    onEmptyTrashRequest: () -> Unit,
    onEmptyLostAndFoundRequest: () -> Unit,
) {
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
            modifier = Modifier.audioClickable(role = Role.Button) { onMoveToTrash(target) },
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
            modifier = Modifier.audioClickable(role = Role.Button) { onDeletePermanentlyRequest(target) },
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
            modifier = Modifier.audioClickable(role = Role.Button) { onEmptyTrashRequest() },
        )
    }

    if (caps.canEmptyLostAndFoundWithConfirm) {
        SafeListItem(
            headlineContent = {
                Text(stringResource(R.string.social_info_empty_lost_and_found_3), color = MaterialTheme.colorScheme.error)
            },
            leadingContent = {
                Icon(
                    Icons.Filled.DeleteSweep,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onEmptyLostAndFoundRequest() }
                .testTag("inventory_sheet_empty_lost_and_found"),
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

@Composable
private fun InventoryActionSheetHeaderThumbnail(
    host: ViewerHost,
    inv: InventoryState,
    target: InventoryTarget,
    headerIcon: ImageVector,
    isHighlighted: Boolean,
) {
    val headerThumbnailId = when (target) {
        is InventoryTarget.Folder -> target.folder.thumbnailId
        is InventoryTarget.Item -> target.item.thumbnailId ?: inv.resolveItem(target.item).thumbnailId
    }?.takeUnless { it == Messages.NULL_UUID }
    val tint = if (isHighlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .size(if (headerThumbnailId != null) 48.dp else 40.dp)
            .testTag("inventory_sheet_header_thumbnail"),
    ) {
        if (headerThumbnailId != null) {
            InventoryThumbnailPreview(
                host = host,
                textureId = headerThumbnailId,
                contentDescription = target.name,
                fallbackIcon = headerIcon,
                fallbackTint = tint,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = headerIcon,
                    contentDescription = null,
                    tint = tint,
                )
            }
        }
    }
}

@Composable
private fun InventoryChangeThumbnailActionRow(
    host: ViewerHost,
    inv: InventoryState,
    target: InventoryTarget,
    onChangeThumbnail: ((InventoryTarget) -> Unit)?,
    aisThumbnailSupportedOverride: Boolean?,
) {
    val canEditThumbnail = onChangeThumbnail != null &&
        (aisThumbnailSupportedOverride ?: host.session.isAisThumbnailSupported) &&
        when (target) {
            is InventoryTarget.Folder -> !inv.isLibraryFolder(target.folder.id) &&
                !inv.isFolderInTrash(target.folder.id) &&
                target.folder.id != inv.trashFolderId()

            is InventoryTarget.Item -> !inv.isLibraryItem(target.item) &&
                !target.item.isLink &&
                !inv.isItemInTrash(target.item) &&
                !inv.isItemInCurrentOutfit(target.item)
        }
    if (canEditThumbnail) {
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.inventory_action_change_thumbnail)) },
            supportingContent = { Text(stringResource(R.string.inventory_action_change_thumbnail_subtitle)) },
            leadingContent = { Icon(Icons.Filled.PhotoLibrary, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onChangeThumbnail.invoke(target) }
                .testTag("inventory_sheet_change_thumbnail"),
        )
    }
}

@Composable
private fun InventoryCopyToFolderActionRow(
    isLibraryItem: Boolean,
    onClick: () -> Unit,
) {
    val copyLabelRes = if (isLibraryItem) {
        R.string.inventory_action_copy_to_my_inventory
    } else {
        R.string.social_info_copy_to_folder
    }
    val copySubtitleRes = if (isLibraryItem) {
        R.string.inventory_action_copy_to_my_inventory_subtitle
    } else {
        R.string.inventory_action_copy_to_folder_subtitle
    }
    SafeListItem(
        headlineContent = { Text(stringResource(copyLabelRes)) },
        supportingContent = { Text(stringResource(copySubtitleRes)) },
        leadingContent = { Icon(Icons.Filled.FolderCopy, contentDescription = null) },
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button, onClick = onClick)
            .testTag("inventory_sheet_copy_item"),
    )
}

@Composable
private fun InventoryClipboardActionSection(
    host: ViewerHost,
    inv: InventoryState,
    target: InventoryTarget,
    onCopyToClipboard: (InventoryItem) -> Unit,
    onPasteIntoFolder: (InventoryFolder) -> Unit,
    onPasteLinkIntoFolder: (InventoryFolder) -> Unit,
) {
    val inventoryClipboard by host.inventoryClipboard.collectAsState()
    val activeGridCacheKey by host.activeGridCacheKey.collectAsState()
    val activeAgentId = host.session.selfId

    if (target is InventoryTarget.Item &&
        InventoryClipboardPolicy.canCopyToClipboard(inv, target.item)
    ) {
        val copyClipboardSubtitleRes = if (InventoryClipboardItem.from(target.item).canPasteCopy) {
            R.string.inventory_action_copy_clipboard_subtitle
        } else {
            R.string.inventory_action_copy_clipboard_link_only_subtitle
        }
        SafeListItem(
            headlineContent = { Text(stringResource(R.string.inventory_action_copy)) },
            supportingContent = { Text(stringResource(copyClipboardSubtitleRes)) },
            leadingContent = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .audioClickable(role = Role.Button) { onCopyToClipboard(target.item) }
                .testTag("inventory_sheet_copy_clipboard"),
        )
    }

    if (target is InventoryTarget.Folder) {
        val copyEntries = InventoryClipboardPolicy.pasteCopyEntries(
            inv,
            target.folder.id,
            inventoryClipboard,
            activeGridCacheKey = activeGridCacheKey,
            activeAgentId = activeAgentId,
        )
        if (copyEntries.isNotEmpty()) {
            SafeListItem(
                headlineContent = { Text(stringResource(R.string.inventory_action_paste)) },
                supportingContent = {
                    Text(
                        if (copyEntries.size == 1) {
                            copyEntries.single().name
                        } else {
                            pluralStringResource(
                                R.plurals.inventory_clipboard_count,
                                copyEntries.size,
                                copyEntries.size,
                            )
                        },
                    )
                },
                leadingContent = { Icon(Icons.Filled.ContentPaste, contentDescription = null) },
                modifier = Modifier
                    .audioClickable(role = Role.Button) { onPasteIntoFolder(target.folder) }
                    .testTag("inventory_sheet_paste"),
            )
        }

        val linkPayloads = InventoryClipboardPolicy.pasteLinkPayloads(
            inv,
            target.folder.id,
            inventoryClipboard,
            activeGridCacheKey = activeGridCacheKey,
            activeAgentId = activeAgentId,
        )
        if (linkPayloads.isNotEmpty()) {
            SafeListItem(
                headlineContent = { Text(stringResource(R.string.inventory_action_paste_as_link)) },
                supportingContent = {
                    Text(
                        if (linkPayloads.size == 1) {
                            linkPayloads.single().name
                        } else {
                            pluralStringResource(
                                R.plurals.inventory_clipboard_count,
                                linkPayloads.size,
                                linkPayloads.size,
                            )
                        },
                    )
                },
                leadingContent = { Icon(Icons.Filled.Link, contentDescription = null) },
                modifier = Modifier
                    .audioClickable(role = Role.Button) { onPasteLinkIntoFolder(target.folder) }
                    .testTag("inventory_sheet_paste_as_link"),
            )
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
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
                                    text = dest.name.ifBlank { stringResource(R.string.social_info_my_inventory) },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = if (isCurrentParent) {
                                        stringResource(
                                            R.string.social_info_breadcrumb_current_folder,
                                            inv.folderBreadcrumb(dest.id),
                                        )
                                    } else {
                                        inv.folderBreadcrumb(dest.id)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingContent = {
                                Icon(Icons.Filled.Folder, contentDescription = stringResource(R.string.notecard_asset_type_folder))
                            },
                            modifier = if (isCurrentParent && disableCurrentParent) {
                                Modifier.fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth().audioClickable(role = Role.Button) {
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
    LAND_AND_MONEY,
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun GroupsScreen(host: ViewerHost) {
    val groups by host.session.groups.collectAsState()
    val activeSessions by host.session.activeGroupSessions.collectAsState()
    val groupChat by host.session.groupChat.collectAsState()
    val liveNotices by host.session.groupNotices.collectAsState()
    val chatUnread by host.session.chatUnreadState.collectAsState()
    val unreadGroupNotices by host.session.unreadGroupNoticeCounts.collectAsState()
    val activeGroupId by host.session.activeGroupId.collectAsState()
    val profiles by host.session.groupProfiles.collectAsState()
    val titlesMap by host.session.groupTitles.collectAsState()
    val rolesMap by host.session.groupRoles.collectAsState()
    val roleMembersMap by host.session.groupRoleMembers.collectAsState()
    val membersMap by host.session.groupMembers.collectAsState()
    val banListsMap by host.session.groupBanLists.collectAsState()
    val parcelsMap by host.session.groupParcels.collectAsState()
    val accountingMap by host.session.groupAccounting.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val friends by host.session.friends.collectAsState()
    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    val friendIds = remember(friends) { friends.mapTo(HashSet(friends.size)) { it.id } }
    val noticesMap by host.session.groupNoticeSummaries.collectAsState()
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_GROUPS] ?: "groups"
    var selectedGroup by remember { mutableStateOf<GroupInfo?>(null) }
    var rolesGroupId by remember(activeGroupId) { mutableStateOf(activeGroupId) }
    var groupSearchQuery by rememberSaveable { mutableStateOf("") }
    var groupSortMode by rememberSaveable { mutableStateOf(GroupListSortMode.ALPHABETICAL) }
    var selectedGroupFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedGroupFilter = remember(selectedGroupFilterId) {
        selectedGroupFilterId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    }
    val modals = remember { GroupsModalState() }
    val uiScope = rememberCoroutineScope()
    val hostSnack = LocalSnackbarHostState.current
    val ctx = LocalContext.current
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val titleUpdateFailedMsg = stringResource(R.string.group_title_update_failed)
    val prefUpdateFailedMsg = stringResource(R.string.group_preference_update_failed)
    val roleTitleLoadFailedMsg = stringResource(R.string.group_role_title_load_failed)
    val roleTitleLoadTimeoutMsg = stringResource(R.string.group_role_title_load_timeout)
    val rolesLoadFailedMsg = stringResource(R.string.group_roles_load_failed)
    val rolesLoadTimeoutMsg = stringResource(R.string.group_roles_load_timeout)
    val showMemberSnackbar: (String) -> Unit = { message ->
        val _ = uiScope.launch {
            val _ = hostSnack?.showSnackbar(message)
        }
    }
    fun runGroupInlineSessionAction(
        failureFallback: String,
        action: () -> Unit,
    ) {
        val _ = runConnectedSessionAction(
            session = host.session,
            disconnectedMessage = disconnectedMsg,
            onDisconnected = showMemberSnackbar,
        ) {
            val _ = runCatching(action).onFailure { err ->
                if (err is CancellationException || err is IllegalStateException) {
                    throw err
                }
                val msg = err.toUserFacingError(ctx, fallbackMessage = failureFallback)
                showMemberSnackbar(msg)
            }
        }
    }
    val cs = MaterialTheme.colorScheme

    if (groups.isEmpty() && liveNotices.isEmpty()) {
        ResponsiveScreenContainer(
            modifier = Modifier.fillMaxSize(),
            maxWidth = 760.dp,
            contentModifier = Modifier.testTag("groups_screen_content"),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LinkpointStateBlock(
                    message = stringResource(R.string.social_groups_grid_sent_no_groups),
                    modifier = Modifier.fillMaxWidth(),
                )
                ThemedButton(
                    onClick = { modals.showCreateGroup = true },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_create_button"),
                ) {
                    Icon(Icons.Filled.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.group_action_create_group))
                }
            }
        }
        if (modals.showCreateGroup) {
            CreateGroupDialog(host = host, onDismiss = { modals.showCreateGroup = false })
        }
        return
    }

    val filteredLiveNotices = remember(liveNotices, selectedGroupFilter) {
        if (selectedGroupFilter == null) liveNotices else liveNotices.filter { it.groupId == selectedGroupFilter }
    }

    val current = selectedGroup?.let { sel -> groups.firstOrNull { it.id == sel.id } }

    if (activeSubView == "roles") {
        GroupsRolesSubView(
            host = host,
            groups = groups,
            activeGroupId = activeGroupId,
            current = current,
            rolesGroupId = rolesGroupId,
            titlesMap = titlesMap,
            rolesMap = rolesMap,
            profiles = profiles,
            isConnected = isConnected,
            disconnectedMsg = disconnectedMsg,
            titleUpdateFailedMsg = titleUpdateFailedMsg,
            roleTitleLoadFailedMsg = roleTitleLoadFailedMsg,
            roleTitleLoadTimeoutMsg = roleTitleLoadTimeoutMsg,
            rolesLoadFailedMsg = rolesLoadFailedMsg,
            rolesLoadTimeoutMsg = rolesLoadTimeoutMsg,
            runGroupInlineSessionAction = ::runGroupInlineSessionAction,
            onSelectRolesGroupId = { rolesGroupId = it },
            onBackToGroups = {
                selectedGroup = null
                host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")
            },
        )
    } else if (current != null) {
        GroupDetailView(
            host = host,
            current = current,
            activeGroupId = activeGroupId,
            profiles = profiles,
            titlesMap = titlesMap,
            rolesMap = rolesMap,
            roleMembersMap = roleMembersMap,
            membersMap = membersMap,
            banListsMap = banListsMap,
            parcelsMap = parcelsMap,
            accountingMap = accountingMap,
            knownNames = knownNames,
            friendIds = friendIds,
            noticesMap = noticesMap,
            liveNotices = liveNotices,
            isConnected = isConnected,
            disconnectedMsg = disconnectedMsg,
            titleUpdateFailedMsg = titleUpdateFailedMsg,
            prefUpdateFailedMsg = prefUpdateFailedMsg,
            roleTitleLoadFailedMsg = roleTitleLoadFailedMsg,
            roleTitleLoadTimeoutMsg = roleTitleLoadTimeoutMsg,
            rolesLoadFailedMsg = rolesLoadFailedMsg,
            rolesLoadTimeoutMsg = rolesLoadTimeoutMsg,
            runGroupInlineSessionAction = ::runGroupInlineSessionAction,
            showMemberSnackbar = showMemberSnackbar,
            uiScope = uiScope,
            ctx = ctx,
            modals = modals,
            onBack = { selectedGroup = null },
        )
    } else {
        GroupsListAndNoticesView(
            host = host,
            groups = groups,
            activeSessions = activeSessions,
            groupChat = groupChat,
            liveNotices = liveNotices,
            filteredLiveNotices = filteredLiveNotices,
            chatUnread = chatUnread,
            unreadGroupNotices = unreadGroupNotices,
            activeGroupId = activeGroupId,
            profiles = profiles,
            titlesMap = titlesMap,
            activeSubView = activeSubView,
            groupSearchQuery = groupSearchQuery,
            onGroupSearchQueryChange = { groupSearchQuery = it },
            groupSortMode = groupSortMode,
            onGroupSortModeChange = { groupSortMode = it },
            selectedGroupFilter = selectedGroupFilter,
            onSelectedGroupFilterIdChange = { selectedGroupFilterId = it },
            onSelectGroup = { selectedGroup = it },
            onOpenGroupRoles = { group ->
                rolesGroupId = group.id
                host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "roles")
            },
            prefUpdateFailedMsg = prefUpdateFailedMsg,
            runGroupInlineSessionAction = ::runGroupInlineSessionAction,
            uiScope = uiScope,
            modals = modals,
        )
    }

    GroupsDialogsHost(
        host = host,
        profiles = profiles,
        rolesMap = rolesMap,
        roleMembersMap = roleMembersMap,
        membersMap = membersMap,
        knownNames = knownNames,
        isConnected = isConnected,
        disconnectedMsg = disconnectedMsg,
        uiScope = uiScope,
        modals = modals,
        onClearSelectedGroup = { selectedGroup = null },
    )
}

private class GroupsModalState {
    var confirmLeave by mutableStateOf<GroupInfo?>(null)
    var showPostNoticeFor by mutableStateOf<GroupInfo?>(null)
    var showInviteFor by mutableStateOf<GroupInfo?>(null)
    var confirmEject by mutableStateOf<Pair<GroupInfo, GroupMember>?>(null)
    var ejectError by mutableStateOf<String?>(null)
    var banActionError by mutableStateOf<String?>(null)
    var showCreateGroup by mutableStateOf(false)
    var showEditInfoFor by mutableStateOf<GroupInfo?>(null)
    var roleEditorState by mutableStateOf<Pair<GroupInfo, GroupRoleData?>?>(null)
    var confirmDeleteRole by mutableStateOf<Pair<GroupInfo, GroupRoleData>?>(null)
    var assignRolesTarget by mutableStateOf<Pair<GroupInfo, GroupMember>?>(null)
    var showAddBanFor by mutableStateOf<GroupInfo?>(null)
    var confirmBanTarget by mutableStateOf<Triple<GroupInfo, UUID, String>?>(null)
    var pendingTeleportOffer by mutableStateOf<Pair<PendingTeleportPrompt, (String) -> Unit>?>(null)
}

@Composable
private fun GroupsRolesSubView(
    host: ViewerHost,
    groups: List<GroupInfo>,
    activeGroupId: UUID?,
    current: GroupInfo?,
    rolesGroupId: UUID?,
    titlesMap: Map<UUID, List<GroupTitle>>,
    rolesMap: Map<UUID, List<GroupRoleData>>,
    profiles: Map<UUID, GroupProfile>,
    isConnected: Boolean,
    disconnectedMsg: String,
    titleUpdateFailedMsg: String,
    roleTitleLoadFailedMsg: String,
    roleTitleLoadTimeoutMsg: String,
    rolesLoadFailedMsg: String,
    rolesLoadTimeoutMsg: String,
    runGroupInlineSessionAction: (String, () -> Unit) -> Unit,
    onSelectRolesGroupId: (UUID) -> Unit,
    onBackToGroups: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val roleGroup = groups.firstOrNull { it.id == rolesGroupId }
        ?: current
        ?: groups.firstOrNull { it.id == activeGroupId }
        ?: groups.firstOrNull()
    val rolesLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val rolesDefaultLocale = Locale.getDefault()
    val rolesPickerGroups = remember(groups, activeGroupId, rolesLocaleTags, rolesDefaultLocale) {
        GroupListSortFilter.filterAndSort(
            groups = groups,
            sortMode = GroupListSortMode.ALPHABETICAL,
            activeGroupId = activeGroupId,
            pinActiveGroup = true,
            locale = rolesDefaultLocale,
        )
    }
    val roleTitlesForSelected = roleGroup?.let { titlesMap[it.id].orEmpty() }.orEmpty()
    val roleListForSelected = roleGroup?.let { rolesMap[it.id].orEmpty() }.orEmpty()
    val roleTitlesLoader = rememberGroupInlineLoader(
        groupId = roleGroup?.id,
        hasData = roleTitlesForSelected.isNotEmpty(),
        isConnected = isConnected,
        session = host.session,
        disconnectedMessage = disconnectedMsg,
        timeoutMessage = roleTitleLoadTimeoutMsg,
        failureMessage = roleTitleLoadFailedMsg,
        request = { targetId -> host.session.requestGroupTitles(targetId) },
    )
    val roleListLoader = rememberGroupInlineLoader(
        groupId = roleGroup?.id,
        hasData = roleListForSelected.isNotEmpty(),
        isConnected = isConnected,
        session = host.session,
        disconnectedMessage = disconnectedMsg,
        timeoutMessage = rolesLoadTimeoutMsg,
        failureMessage = rolesLoadFailedMsg,
        request = { targetId -> host.session.requestGroupRoles(targetId) },
    )
    ResponsiveLazyColumn(
        modifier = Modifier.fillMaxSize(),
        listModifier = Modifier.testTag("groups_roles_view"),
        maxWidth = 760.dp,
    ) {
        item(key = "roles_back_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onBackToGroups,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("groups_roles_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.social_info_back_to_groups))
                }
                if (roleGroup != null) {
                    Text(
                        text = roleGroup.name.ifBlank { stringResource(R.string.notif_fallback_group) },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("groups_roles_selected_group_title"),
                    )
                }
            }
        }
        if (rolesPickerGroups.size > 1) {
            item(key = "roles_group_picker") {
                ThemedFlowActionRow(
                    modifier = Modifier
                        .selectableGroup()
                        .testTag("roles_group_picker"),
                    horizontalSpacing = 6.dp,
                ) {
                    rolesPickerGroups.forEach { g ->
                        ThemedChip(
                            selected = roleGroup?.id == g.id,
                            onClick = { onSelectRolesGroupId(g.id) },
                            label = { Text(g.name.ifBlank { "—" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("roles_group_chip_${g.id}"),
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
                    title = stringResource(
                        R.string.social_info_group_active_title_header,
                        LocaleFormatters.isolateBidi(roleGroup.name.ifBlank { stringResource(R.string.notif_fallback_group) }),
                    ),
                    subtitle = activeTitle,
                ) {
                    if (roleTitles.isEmpty()) {
                        GroupInlineLoaderStateView(
                            state = roleTitlesLoader.state,
                            loadingText = stringResource(R.string.group_role_title_loading),
                            onRetry = roleTitlesLoader.retry,
                            loadingTestTag = "group_roles_titles_loading",
                            errorTestTag = "group_roles_titles_error",
                            retryTestTag = "group_roles_titles_retry",
                        )
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            roleTitles.forEach { roleTitle ->
                                ThemedHudChip(
                                    label = roleTitle.title.ifBlank { "—" },
                                    icon = Icons.Filled.Badge,
                                    selected = roleTitle.selected,
                                    onClick = {
                                        runGroupInlineSessionAction(titleUpdateFailedMsg) {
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
                ThemedSectionTitle(stringResource(R.string.social_info_group_roles_count, roleList.size))
            }
            if (roleList.isEmpty()) {
                item(key = "roles_loading") {
                    val fallbackGroupName = stringResource(R.string.group_roles_this_group)
                    GroupInlineLoaderStateView(
                        state = roleListLoader.state,
                        loadingText = stringResource(
                            R.string.group_roles_loading_hint,
                            LocaleFormatters.isolateBidi(roleGroup.name.ifBlank { fallbackGroupName }),
                        ),
                        onRetry = roleListLoader.retry,
                        loadingTestTag = "group_roles_list_loading",
                        errorTestTag = "group_roles_list_error",
                        retryTestTag = "group_roles_list_retry",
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
                                    text = stringResource(R.string.group_role_title_prefix, LocaleFormatters.isolateBidi(role.title)),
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
                            GroupRoleAbilityChips(
                                powers = role.powers,
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .testTag("group_role_powers_${role.roleId}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupDetailView(
    host: ViewerHost,
    current: GroupInfo,
    activeGroupId: UUID?,
    profiles: Map<UUID, GroupProfile>,
    titlesMap: Map<UUID, List<GroupTitle>>,
    rolesMap: Map<UUID, List<GroupRoleData>>,
    roleMembersMap: Map<UUID, Map<UUID, Set<UUID>>>,
    membersMap: Map<UUID, GroupMembersState>,
    banListsMap: Map<UUID, GroupBanListState>,
    parcelsMap: Map<UUID, GroupParcelsState>,
    accountingMap: Map<UUID, GroupAccountingState>,
    knownNames: Map<UUID, String>,
    friendIds: Set<UUID>,
    noticesMap: Map<UUID, List<GroupNoticeSummary>>,
    liveNotices: List<GroupNotice>,
    isConnected: Boolean,
    disconnectedMsg: String,
    titleUpdateFailedMsg: String,
    prefUpdateFailedMsg: String,
    roleTitleLoadFailedMsg: String,
    roleTitleLoadTimeoutMsg: String,
    rolesLoadFailedMsg: String,
    rolesLoadTimeoutMsg: String,
    runGroupInlineSessionAction: (String, () -> Unit) -> Unit,
    showMemberSnackbar: (String) -> Unit,
    uiScope: CoroutineScope,
    ctx: android.content.Context,
    modals: GroupsModalState,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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
    val canViewAccounting = GroupPowers.hasPower(effectivePowers, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)
    val canChangeIdentity = GroupPowers.hasPower(effectivePowers, GroupPowers.GROUP_CHANGE_IDENTITY)
    val canManageMemberRoles = GroupPowers.hasPower(effectivePowers, GroupPowers.ROLE_ASSIGN_MEMBER) ||
        GroupPowers.hasPower(effectivePowers, GroupPowers.ROLE_REMOVE_MEMBER)
    val ownerRoleId = profile?.ownerRole ?: Messages.NULL_UUID
    val banListState = banListsMap[current.id] ?: GroupBanListState(
        groupId = current.id,
        capAvailable = host.session.hasGroupBanListCap(),
    )
    val parcelsState = parcelsMap[current.id] ?: GroupParcelsState(groupId = current.id)
    val accountingState = accountingMap[current.id] ?: GroupAccountingState(groupId = current.id)
    val totalContributedTier = remember(membersState) {
        if (membersState.complete) {
            membersState.totalContribution ?: membersState.members.sumOf { it.contribution }
        } else {
            null
        }
    }
    val teleportFailedMsg = stringResource(R.string.group_land_teleport_failed)
    val landOfflineMsg = stringResource(R.string.group_land_offline_error)
    var accountingSubView by remember(current.id) { mutableStateOf(GroupAccountingSubView.PLANNING) }
    var accountingInterval by remember(current.id) { mutableIntStateOf(0) }
    var landTeleportError by remember(current.id) { mutableStateOf<String?>(null) }
    fun requestGroupParcelsSafe() {
        val _ = runConnectedSessionAction(
            session = host.session,
            disconnectedMessage = landOfflineMsg,
            onDisconnected = { msg -> host.session.recordGroupParcelsError(current.id, msg) },
        ) {
            val _ = host.session.requestGroupParcels(current.id)
        }
    }
    fun requestGroupAccountingSafe(
        subView: GroupAccountingSubView,
        interval: Int,
    ) {
        if (!canViewAccounting) return
        val _ = runConnectedSessionAction(
            session = host.session,
            disconnectedMessage = landOfflineMsg,
            onDisconnected = { msg ->
                host.session.recordGroupAccountingError(
                    groupId = current.id,
                    subView = subView,
                    message = msg,
                    currentInterval = interval,
                )
            },
        ) {
            when (subView) {
                GroupAccountingSubView.PLANNING -> {
                    val _ = host.session.requestGroupAccountSummary(
                        groupId = current.id,
                        currentInterval = interval,
                    )
                }

                GroupAccountingSubView.DETAILS -> {
                    val _ = host.session.requestGroupAccountDetails(
                        groupId = current.id,
                        currentInterval = interval,
                    )
                }

                GroupAccountingSubView.SALES -> {
                    val _ = host.session.requestGroupAccountTransactions(
                        groupId = current.id,
                        currentInterval = interval,
                    )
                }
            }
        }
    }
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
    var noticeSearch by remember(current.id) { mutableStateOf("") }
    var noticeAttachmentsOnly by remember(current.id) { mutableStateOf(false) }
    var noticeSortMode by remember(current.id) { mutableStateOf(GroupNoticeSortMode.DATE_DESC) }
    var noticeSortMenuExpanded by remember(current.id) { mutableStateOf(false) }
    var expandedNoticeId by remember(current.id) { mutableStateOf<UUID?>(null) }
    var loadingNoticeId by remember(current.id) { mutableStateOf<UUID?>(null) }
    var noticeLoadError by remember(current.id) { mutableStateOf<Pair<UUID, String>?>(null) }
    var noticeLoadAttempt by remember(current.id) { mutableIntStateOf(0) }
    var noticesRefreshing by remember(current.id) { mutableStateOf(false) }
    var noticeRefreshNonce by remember(current.id) { mutableIntStateOf(0) }
    val noticeLoadFailedMsg = stringResource(R.string.group_notice_load_failed)
    val noticeLoadTimeoutMsg = stringResource(R.string.group_notice_load_timeout)
    fun requestNoticeBodySafe(noticeId: UUID) {
        noticeLoadError = null
        loadingNoticeId = noticeId
        noticeLoadAttempt++
        var errorMsg: String? = null
        val dispatched = try {
            runConnectedSessionAction(
                session = host.session,
                disconnectedMessage = disconnectedMsg,
                onDisconnected = { errorMsg = it },
            ) {
                host.session.requestGroupNoticeBody(noticeId)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            errorMsg = e.toUserFacingError(ctx, fallbackMessage = noticeLoadFailedMsg)
            false
        }
        if (!dispatched) {
            loadingNoticeId = null
            noticeLoadError = noticeId to (errorMsg ?: noticeLoadFailedMsg)
        }
    }
    val groupTitlesLoader = rememberGroupInlineLoader(
        groupId = current.id,
        hasData = groupTitles.isNotEmpty(),
        isConnected = isConnected,
        session = host.session,
        disconnectedMessage = disconnectedMsg,
        timeoutMessage = roleTitleLoadTimeoutMsg,
        failureMessage = roleTitleLoadFailedMsg,
        request = { targetId -> host.session.requestGroupTitles(targetId) },
    )
    val groupRolesLoader = rememberGroupInlineLoader(
        groupId = current.id,
        hasData = groupRoles.isNotEmpty(),
        isConnected = isConnected,
        session = host.session,
        disconnectedMessage = disconnectedMsg,
        timeoutMessage = rolesLoadTimeoutMsg,
        failureMessage = rolesLoadFailedMsg,
        enabled = activeTab == GroupDetailTab.ROLES,
        request = { targetId ->
            host.session.requestGroupRoles(targetId)
            host.session.requestGroupRoleMembers(targetId)
        },
    )
    val liveNoticesById = remember(groupLiveNotices) { groupLiveNotices.associateBy { it.id } }
    val topLiveNotices = remember(groupLiveNotices, expandedNoticeId) {
        val expanded = expandedNoticeId
        if (expanded == null) groupLiveNotices else groupLiveNotices.filterNot { it.id == expanded }
    }
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val filteredArchivedNotices = remember(
        archivedNotices,
        noticeSearch,
        noticeAttachmentsOnly,
        noticeSortMode,
        activeLocaleTags,
        defaultLocale,
    ) {
        GroupNoticeSortFilter.filterAndSort(
            notices = archivedNotices,
            query = noticeSearch,
            attachmentsOnly = noticeAttachmentsOnly,
            sortMode = noticeSortMode,
            locale = defaultLocale,
        )
    }
    val filteredMembers = remember(membersState.members, knownNames, memberSearch, selectedRoleFilter) {
        val query = memberSearch.trim().lowercase()
        membersState.members.filter { member ->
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
    }

    val displayedMembers = remember(filteredMembers, visibleMemberLimit) {
        filteredMembers.take(visibleMemberLimit)
    }
    val missingDisplayedMemberIds = remember(activeTab, displayedMembers, knownNames) {
        if (activeTab != GroupDetailTab.MEMBERS) {
            emptyList()
        } else {
            displayedMembers
                .asSequence()
                .map { it.agentId }
                .filter { it != Messages.NULL_UUID && !knownNames.containsKey(it) }
                .toList()
        }
    }

    LaunchedEffect(missingDisplayedMemberIds, isConnected) {
        if (isConnected && missingDisplayedMemberIds.isNotEmpty()) {
            host.session.requestNames(missingDisplayedMemberIds)
        }
    }

    LaunchedEffect(current.id) {
        host.session.markGroupNoticesRead(current.id)
        val _ = runCatching {
            host.session.requestGroupProfile(current.id)
            host.session.requestGroupNotices(current.id)
        }
    }

    LaunchedEffect(loadingNoticeId, noticeLoadError, liveNoticesById) {
        val target = loadingNoticeId
        if (target != null && liveNoticesById.containsKey(target)) {
            loadingNoticeId = null
        }
        val failedTarget = noticeLoadError?.first
        if (failedTarget != null && liveNoticesById.containsKey(failedTarget)) {
            noticeLoadError = null
        }
    }

    LaunchedEffect(loadingNoticeId, noticeLoadAttempt) {
        val target = loadingNoticeId ?: return@LaunchedEffect
        delay(GROUP_INLINE_LOAD_TIMEOUT_MS)
        if (loadingNoticeId == target && !liveNoticesById.containsKey(target)) {
            loadingNoticeId = null
            noticeLoadError = target to noticeLoadTimeoutMsg
        }
    }

    LaunchedEffect(current.id, noticeRefreshNonce) {
        if (noticeRefreshNonce > 0) {
            noticesRefreshing = true
            try {
                host.session.requestGroupNotices(current.id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Disconnected or failed request; clear refresh indicator after brief feedback.
            }
            delay(600L)
            noticesRefreshing = false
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

            GroupDetailTab.ROLES -> Unit

            GroupDetailTab.BANS -> {
                if (canBanAccess) {
                    modals.banActionError = null
                    val _ = host.session.fetchGroupBanList(current.id)
                }
            }

            GroupDetailTab.LAND_AND_MONEY -> {
                landTeleportError = null
                requestGroupParcelsSafe()
                if (membersState.members.isEmpty() && !membersState.loading) {
                    val _ = runConnectedSessionAction(host.session) {
                        host.session.requestGroupMembers(current.id)
                    }
                }
                requestGroupAccountingSafe(accountingSubView, accountingInterval)
            }

            else -> Unit
        }
    }

    PredictiveBackContentHost(
        enabled = true,
        onBack = { onBack() },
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
                ThemedIconButton(
                    onClick = { onBack() },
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

            val groupDetailTabs = listOf(
                SubViewEntry("overview", stringResource(R.string.social_group_tab_overview)),
                SubViewEntry("notices", stringResource(R.string.social_group_tab_notices)),
                SubViewEntry("members", stringResource(R.string.social_group_tab_members)),
                SubViewEntry("roles", stringResource(R.string.social_group_tab_roles)),
                SubViewEntry("bans", stringResource(R.string.social_group_tab_bans)),
                SubViewEntry("land_and_money", stringResource(R.string.social_group_tab_land_and_money)),
            )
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
                        "bans" -> stringResource(R.string.group_tab_bans)
                        else -> stringResource(R.string.group_tab_land_and_money)
                    }
                },
                testTagProvider = { entry ->
                    when (entry.id) {
                        "overview" -> "group_tab_overview"
                        "notices" -> "group_tab_notices"
                        "members" -> "group_tab_members"
                        "roles" -> "group_tab_roles"
                        "bans" -> "group_tab_bans"
                        else -> "group_tab_land_and_money"
                    }
                },
            )

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = LocalLinkpointLook.current.densityTokens.screenContentPadding,
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                when (activeTab) {
                    GroupDetailTab.OVERVIEW -> groupDetailOverviewItems(
                        host = host, current = current, profile = profile,
                        groupTitles = groupTitles, groupRoles = groupRoles,
                        groupTitlesLoader = groupTitlesLoader,
                        activeRoleTitle = activeRoleTitle,
                        totalMembersCount = totalMembersCount,
                        totalRolesCount = totalRolesCount, totalContributedTier = totalContributedTier,
                        isActive = isActive, canChangeIdentity = canChangeIdentity,
                        canSendNotices = canSendNotices, canInvite = canInvite,
                        titleUpdateFailedMsg = titleUpdateFailedMsg,
                        prefUpdateFailedMsg = prefUpdateFailedMsg,
                        runGroupInlineSessionAction = runGroupInlineSessionAction,
                        modals = modals, cs = cs,
                    )

                    GroupDetailTab.NOTICES -> groupDetailNoticesItems(
                        host = host, current = current, canSendNotices = canSendNotices,
                        noticeSearch = noticeSearch, onNoticeSearchChange = { noticeSearch = it },
                        noticeAttachmentsOnly = noticeAttachmentsOnly,
                        onNoticeAttachmentsOnlyChange = { noticeAttachmentsOnly = it },
                        noticeSortMode = noticeSortMode, onNoticeSortModeChange = { noticeSortMode = it },
                        noticeSortMenuExpanded = noticeSortMenuExpanded,
                        onNoticeSortMenuExpandedChange = { noticeSortMenuExpanded = it },
                        noticesRefreshing = noticesRefreshing,
                        onRefreshNotices = { noticeRefreshNonce += 1 },
                        topLiveNotices = topLiveNotices,
                        archivedNotices = archivedNotices,
                        filteredArchivedNotices = filteredArchivedNotices,
                        liveNoticesById = liveNoticesById,
                        expandedNoticeId = expandedNoticeId,
                        onExpandedNoticeIdChange = { expandedNoticeId = it },
                        loadingNoticeId = loadingNoticeId,
                        onLoadingNoticeIdChange = { loadingNoticeId = it },
                        noticeLoadError = noticeLoadError,
                        onNoticeLoadErrorChange = { noticeLoadError = it },
                        requestNoticeBodySafe = ::requestNoticeBodySafe,
                        modals = modals, uiScope = uiScope, cs = cs,
                    )

                    GroupDetailTab.MEMBERS -> groupDetailMembersItems(
                        host = host, current = current, membersState = membersState,
                        groupRoles = groupRoles, knownNames = knownNames, friendIds = friendIds,
                        activeRoleTitle = activeRoleTitle, totalRolesCount = totalRolesCount,
                        totalMembersCount = totalMembersCount, canSendNotices = canSendNotices,
                        banListState = banListState,
                        isConnected = isConnected, canInvite = canInvite, canEject = canEject,
                        canBanAccess = canBanAccess, canManageMemberRoles = canManageMemberRoles,
                        memberSearch = memberSearch, onMemberSearchChange = { memberSearch = it },
                        selectedRoleFilter = selectedRoleFilter,
                        onSelectedRoleFilterChange = { selectedRoleFilter = it },
                        roleFilterExpanded = roleFilterExpanded,
                        onRoleFilterExpandedChange = { roleFilterExpanded = it },
                        visibleMemberLimit = visibleMemberLimit,
                        onVisibleMemberLimitChange = { visibleMemberLimit = it },
                        filteredMembers = filteredMembers, displayedMembers = displayedMembers,
                        disconnectedMsg = disconnectedMsg, showMemberSnackbar = showMemberSnackbar,
                        modals = modals, ctx = ctx, cs = cs,
                    )

                    GroupDetailTab.ROLES, GroupDetailTab.BANS, GroupDetailTab.LAND_AND_MONEY ->
                        groupDetailAdminTabItems(
                            activeTab = activeTab, host = host, current = current,
                            groupRoles = groupRoles, roleMembersMap = roleMembersMap,
                            effectivePowers = effectivePowers, ownerRoleId = ownerRoleId,
                            banListState = banListState, canBanAccess = canBanAccess,
                            knownNames = knownNames, unbanFailedMsg = unbanFailedMsg,
                            parcelsState = parcelsState, accountingState = accountingState,
                            totalContributedTier = totalContributedTier,
                            canViewAccounting = canViewAccounting,
                            accountingSubView = accountingSubView,
                            onAccountingSubViewChange = { accountingSubView = it },
                            accountingInterval = accountingInterval,
                            onAccountingIntervalChange = { accountingInterval = it },
                            landTeleportError = landTeleportError,
                            onLandTeleportErrorChange = { landTeleportError = it },
                            teleportFailedMsg = teleportFailedMsg,
                            landOfflineMsg = landOfflineMsg,
                            isConnected = isConnected, uiScope = uiScope, modals = modals,
                            requestGroupParcelsSafe = ::requestGroupParcelsSafe,
                            requestGroupAccountingSafe = ::requestGroupAccountingSafe,
                            rolesLoadState = groupRolesLoader.state,
                            onRetryRoles = groupRolesLoader.retry,
                        )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
}

private fun LazyListScope.groupDetailOverviewItems(
    host: ViewerHost,
    current: GroupInfo,
    profile: GroupProfile?,
    groupTitles: List<GroupTitle>,
    groupRoles: List<GroupRoleData>,
    groupTitlesLoader: GroupInlineLoaderController,
    activeRoleTitle: String,
    totalMembersCount: Int,
    totalRolesCount: Int,
    totalContributedTier: Int?,
    isActive: Boolean,
    canChangeIdentity: Boolean,
    canSendNotices: Boolean,
    canInvite: Boolean,
    titleUpdateFailedMsg: String,
    prefUpdateFailedMsg: String,
    runGroupInlineSessionAction: (String, () -> Unit) -> Unit,
    modals: GroupsModalState,
    cs: ColorScheme,
) {
    item(key = "grp_role_card") {
        GroupActiveRoleCard(
            activeRoleTitle = activeRoleTitle,
            roleCount = totalRolesCount,
            canSendNotices = canSendNotices,
            canInvite = canInvite,
            onPostNotice = { modals.showPostNoticeFor = current },
            onInviteMember = {
                val _ = runCatching {
                    if (groupRoles.isEmpty()) host.session.requestGroupRoles(current.id)
                }
                modals.showInviteFor = current
            },
        )
    }

    item(key = "grp_titles_picker") {
        ThemedToolPanel(
            title = stringResource(R.string.group_role_title_section),
            subtitle = activeRoleTitle,
        ) {
            if (groupTitles.isEmpty()) {
                GroupInlineLoaderStateView(
                    state = groupTitlesLoader.state,
                    loadingText = stringResource(R.string.group_role_title_loading),
                    onRetry = groupTitlesLoader.retry,
                    loadingTestTag = "group_detail_titles_loading",
                    errorTestTag = "group_detail_titles_error",
                    retryTestTag = "group_detail_titles_retry",
                )
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    groupTitles.forEach { roleTitle ->
                        val label = roleTitle.title.ifBlank { "—" }
                        ThemedHudChip(
                            label = label,
                            icon = Icons.Filled.Badge,
                            selected = roleTitle.selected,
                            onClick = {
                                runGroupInlineSessionAction(titleUpdateFailedMsg) {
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
                    runGroupInlineSessionAction(prefUpdateFailedMsg) {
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
                    runGroupInlineSessionAction(prefUpdateFailedMsg) {
                        host.session.setGroupAcceptNotices(
                            groupId = current.id,
                            acceptNotices = current.acceptNotices,
                            listInProfile = visible,
                        )
                    }
                },
                modifier = Modifier.testTag("group_toggle_show_in_profile"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
            val groupSilenceState by host.groupChatSilence.collectAsState()
            var silenceClockMs by remember(current.id) { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(groupSilenceState, current.id) {
                while (true) {
                    val now = System.currentTimeMillis()
                    silenceClockMs = now
                    val persistedRule = groupSilenceState.persisted[current.id] as? PersistedGroupSilence.SnoozedUntil
                        ?: break
                    val remaining = persistedRule.expiresAtMs - now
                    if (remaining <= 0L) break
                    kotlinx.coroutines.delay(minOf(remaining + 50L, 30_000L).coerceAtLeast(1_000L))
                }
            }
            GroupChatSilencePreferenceRow(
                groupName = current.name.ifBlank { "—" },
                activeRule = groupSilenceState.activeRuleFor(current.id, silenceClockMs),
                nowMs = silenceClockMs,
                onSilence = { duration -> host.silenceGroup(current.id, duration) },
                onUnmute = { host.unmuteGroup(current.id) },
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
                onClick = { modals.showEditInfoFor = current },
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
                onClick = { modals.confirmLeave = current },
                modifier = Modifier.testTag("group_leave_button"),
            )
        }
    }
}

private fun LazyListScope.groupDetailNoticesItems(
    host: ViewerHost,
    current: GroupInfo,
    canSendNotices: Boolean,
    noticeSearch: String,
    onNoticeSearchChange: (String) -> Unit,
    noticeAttachmentsOnly: Boolean,
    onNoticeAttachmentsOnlyChange: (Boolean) -> Unit,
    noticeSortMode: GroupNoticeSortMode,
    onNoticeSortModeChange: (GroupNoticeSortMode) -> Unit,
    noticeSortMenuExpanded: Boolean,
    onNoticeSortMenuExpandedChange: (Boolean) -> Unit,
    noticesRefreshing: Boolean,
    onRefreshNotices: () -> Unit,
    topLiveNotices: List<GroupNotice>,
    archivedNotices: List<GroupNoticeSummary>,
    filteredArchivedNotices: List<GroupNoticeSummary>,
    liveNoticesById: Map<UUID, GroupNotice>,
    expandedNoticeId: UUID?,
    onExpandedNoticeIdChange: (UUID?) -> Unit,
    loadingNoticeId: UUID?,
    onLoadingNoticeIdChange: (UUID?) -> Unit,
    noticeLoadError: Pair<UUID, String>?,
    onNoticeLoadErrorChange: (Pair<UUID, String>?) -> Unit,
    requestNoticeBodySafe: (UUID) -> Unit,
    modals: GroupsModalState,
    uiScope: CoroutineScope,
    cs: ColorScheme,
) {
    if (canSendNotices) {
        item(key = "grp_post_notice_cta") {
            ThemedButton(
                onClick = { modals.showPostNoticeFor = current },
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

    if (topLiveNotices.isNotEmpty()) {
        item(key = "grp_live_notice_cards_hdr") {
            ThemedSectionTitle(stringResource(R.string.social_info_received_notices_count, topLiveNotices.size))
        }
        items(topLiveNotices, key = { "detail_notice_${it.id}" }) { notice ->
            GroupNoticeCard(notice = notice, host = host, exportScope = uiScope, showGroupName = false)
        }
    }

    item(key = "grp_notices_hdr") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ThemedSectionTitle(
                title = stringResource(
                    R.string.social_info_group_notices_count,
                    filteredArchivedNotices.size,
                ),
                modifier = Modifier.weight(1f),
            )
            ThemedIconButton(
                onClick = { onRefreshNotices() },
                enabled = !noticesRefreshing,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("group_notices_refresh_button"),
            ) {
                if (noticesRefreshing) {
                    CrystalLoader(
                        modifier = Modifier
                            .size(18.dp)
                            .testTag("group_notices_refresh_progress"),
                        variant = CrystalLoaderVariant.Inline,
                        contentDescription = null,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.group_notices_refresh_cd),
                    )
                }
            }
        }
    }

    item(key = "grp_notices_controls") {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            ThemedTextField(
                value = noticeSearch,
                onValueChange = { onNoticeSearchChange(it) },
                placeholder = {
                    Text(stringResource(R.string.group_notices_search_placeholder))
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = if (noticeSearch.isNotEmpty()) {
                    {
                        ThemedIconButton(
                            onClick = { onNoticeSearchChange("") },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("group_notices_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = stringResource(
                                    R.string.group_notices_search_clear_cd,
                                ),
                            )
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("group_notices_search_input"),
            )
            ThemedFlowActionRow {
                ThemedChip(
                    selected = noticeAttachmentsOnly,
                    onClick = { onNoticeAttachmentsOnlyChange(!noticeAttachmentsOnly) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.AttachFile,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = {
                        Text(stringResource(R.string.group_notices_filter_attachments))
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_notices_attachments_filter_chip"),
                )
                Box {
                    val sortLabelRes = when (noticeSortMode) {
                        GroupNoticeSortMode.DATE_DESC -> R.string.group_notices_sort_date_desc
                        GroupNoticeSortMode.DATE_ASC -> R.string.group_notices_sort_date_asc
                        GroupNoticeSortMode.SUBJECT_ASC -> R.string.group_notices_sort_subject_asc
                        GroupNoticeSortMode.SENDER_ASC -> R.string.group_notices_sort_sender_asc
                    }
                    ThemedChip(
                        selected = noticeSortMode != GroupNoticeSortMode.DATE_DESC,
                        onClick = { onNoticeSortMenuExpandedChange(true) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.SortByAlpha,
                                contentDescription = stringResource(
                                    R.string.group_notices_sort_cd,
                                ),
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text(stringResource(sortLabelRes)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("group_notices_sort_button"),
                    )
                    ThemedDropdownMenu(
                        expanded = noticeSortMenuExpanded,
                        onDismissRequest = { onNoticeSortMenuExpandedChange(false) },
                    ) {
                        GroupNoticeSortMode.entries.forEach { mode ->
                            val modeLabelRes = when (mode) {
                                GroupNoticeSortMode.DATE_DESC ->
                                    R.string.group_notices_sort_date_desc

                                GroupNoticeSortMode.DATE_ASC ->
                                    R.string.group_notices_sort_date_asc

                                GroupNoticeSortMode.SUBJECT_ASC ->
                                    R.string.group_notices_sort_subject_asc

                                GroupNoticeSortMode.SENDER_ASC ->
                                    R.string.group_notices_sort_sender_asc
                            }
                            ThemedDropdownMenuItem(
                                text = { Text(stringResource(modeLabelRes)) },
                                trailingIcon = if (noticeSortMode == mode) {
                                    { Icon(Icons.Filled.Check, contentDescription = null) }
                                } else {
                                    null
                                },
                                selected = noticeSortMode == mode,
                                onClick = {
                                    onNoticeSortModeChange(mode)
                                    onNoticeSortMenuExpandedChange(false)
                                },
                                modifier = Modifier.testTag(
                                    "group_notices_sort_option_${mode.name.lowercase(Locale.ROOT)}",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (archivedNotices.isEmpty()) {
        item(key = "grp_no_notices") {
            Text(
                stringResource(R.string.social_info_no_archived_notices_returned_by),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }
    } else if (filteredArchivedNotices.isEmpty()) {
        item(key = "grp_no_filtered_notices") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp)
                    .testTag("group_notices_empty_filter_state"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Text(
                    text = stringResource(R.string.group_notices_empty_filter),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                ThemedButton(
                    onClick = {
                        onNoticeSearchChange("")
                        onNoticeAttachmentsOnlyChange(false)
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_notices_filter_reset_button"),
                ) {
                    Text(stringResource(R.string.group_notices_filter_reset))
                }
            }
        }
    } else {
        items(filteredArchivedNotices, key = { it.noticeId }) { n ->
            val isExpanded = expandedNoticeId == n.noticeId
            val isLoading = loadingNoticeId == n.noticeId
            val loadedNotice = liveNoticesById[n.noticeId]
            val noticeError = noticeLoadError?.takeIf { it.first == n.noticeId }?.second
            val formattedDate = remember(n.timestamp) {
                GroupNoticeSortFilter.formatTimestamp(n.timestamp)
            }
            val attachmentLabel = if (n.hasAttachment) {
                n.attachmentTypeLabel
                    ?: stringResource(R.string.group_notice_attachment_generic)
            } else {
                null
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        if (isExpanded) {
                            cs.primary.copy(alpha = 0.65f)
                        } else {
                            cs.outlineVariant.copy(alpha = 0.45f)
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_notice_row_${n.noticeId}")
                        .audioClickable(role = Role.Button) {
                            if (isExpanded) {
                                onExpandedNoticeIdChange(null)
                                if (loadingNoticeId == n.noticeId) {
                                    onLoadingNoticeIdChange(null)
                                }
                                if (noticeLoadError?.first == n.noticeId) {
                                    onNoticeLoadErrorChange(null)
                                }
                            } else {
                                onExpandedNoticeIdChange(n.noticeId)
                                if (loadedNotice == null) {
                                    requestNoticeBodySafe(n.noticeId)
                                } else {
                                    onLoadingNoticeIdChange(null)
                                    if (noticeLoadError?.first == n.noticeId) {
                                        onNoticeLoadErrorChange(null)
                                    }
                                }
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Icon(
                            Icons.Filled.Campaign,
                            contentDescription = null,
                            tint = cs.primary,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = n.subject.ifBlank {
                                    stringResource(R.string.group_notice_no_subject)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            val senderText = stringResource(
                                R.string.social_info_by_sender,
                                LocaleFormatters.isolateBidi(n.fromName.ifBlank { "—" }),
                            )
                            val metaText = if (formattedDate != null) {
                                "$senderText · $formattedDate"
                            } else {
                                senderText
                            }
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.testTag("group_notice_meta_${n.noticeId}"),
                            )
                            if (attachmentLabel != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AttachFile,
                                        contentDescription = null,
                                        tint = cs.secondary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = attachmentLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.secondary,
                                        modifier = Modifier.testTag(
                                            "group_notice_attachment_${n.noticeId}",
                                        ),
                                    )
                                }
                            }
                        }
                        if (isLoading) {
                            CrystalLoader(
                                modifier = Modifier.size(16.dp),
                                variant = CrystalLoaderVariant.Inline,
                                contentDescription = null,
                            )
                        } else {
                            Text(
                                text = stringResource(
                                    if (isExpanded) {
                                        R.string.group_notice_hide
                                    } else {
                                        R.string.social_info_read
                                    },
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.primary,
                            )
                        }
                    }
                }
                if (isExpanded) {
                    if (loadedNotice != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("group_notice_inline_body_${n.noticeId}"),
                        ) {
                            GroupNoticeCard(
                                notice = loadedNotice,
                                host = host,
                                exportScope = uiScope,
                                showGroupName = false,
                            )
                        }
                    } else if (isLoading) {
                        LinkpointLoadingState(
                            layout = LinkpointLoadingLayout.Inline,
                            size = 16.dp,
                            label = stringResource(R.string.group_notice_loading),
                            labelStyle = MaterialTheme.typography.bodySmall,
                            labelColor = cs.onSurfaceVariant,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("group_notice_loading_${n.noticeId}"),
                        )
                    } else if (noticeError != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("group_notice_error_${n.noticeId}"),
                            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            ThemedInlineStatusText(
                                text = noticeError,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.error,
                                liveRegionMode = LiveRegionMode.Assertive,
                                modifier = Modifier.testTag("group_notice_error_message_${n.noticeId}"),
                            )
                            ThemedButton(
                                onClick = { requestNoticeBodySafe(n.noticeId) },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("group_notice_retry_${n.noticeId}"),
                            ) {
                                Text(stringResource(R.string.action_retry))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.groupDetailMembersItems(
    host: ViewerHost,
    current: GroupInfo,
    membersState: GroupMembersState,
    groupRoles: List<GroupRoleData>,
    knownNames: Map<UUID, String>,
    friendIds: Set<UUID>,
    activeRoleTitle: String,
    totalRolesCount: Int,
    totalMembersCount: Int,
    canSendNotices: Boolean,
    banListState: GroupBanListState,
    isConnected: Boolean,
    canInvite: Boolean,
    canEject: Boolean,
    canBanAccess: Boolean,
    canManageMemberRoles: Boolean,
    memberSearch: String,
    onMemberSearchChange: (String) -> Unit,
    selectedRoleFilter: String?,
    onSelectedRoleFilterChange: (String?) -> Unit,
    roleFilterExpanded: Boolean,
    onRoleFilterExpandedChange: (Boolean) -> Unit,
    visibleMemberLimit: Int,
    onVisibleMemberLimitChange: (Int) -> Unit,
    filteredMembers: List<GroupMember>,
    displayedMembers: List<GroupMember>,
    disconnectedMsg: String,
    showMemberSnackbar: (String) -> Unit,
    modals: GroupsModalState,
    ctx: android.content.Context,
    cs: ColorScheme,
) {
    item(key = "grp_members_role_card") {
        GroupActiveRoleCard(
            activeRoleTitle = activeRoleTitle,
            roleCount = totalRolesCount,
            canSendNotices = canSendNotices,
            canInvite = canInvite,
            onPostNotice = { modals.showPostNoticeFor = current },
            onInviteMember = { modals.showInviteFor = current },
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
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            ThemedTextField(
                value = memberSearch,
                onValueChange = { onMemberSearchChange(it) },
                placeholder = { Text(searchHint) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    Box {
                        val activeRoleFilter = selectedRoleFilter
                        val roleFilterStateDescription = if (activeRoleFilter != null) {
                            stringResource(R.string.group_filter_roles_state_active, activeRoleFilter)
                        } else {
                            stringResource(R.string.group_filter_role_all)
                        }
                        ThemedIconButton(
                            onClick = { onRoleFilterExpandedChange(true) },
                            stateDescription = roleFilterStateDescription,
                            activeContainer = activeRoleFilter != null,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                Icons.Filled.Tune,
                                contentDescription = stringResource(R.string.group_filter_roles_cd),
                                tint = if (activeRoleFilter != null) cs.primary else cs.onSurfaceVariant,
                            )
                        }
                        ThemedDropdownMenu(
                            expanded = roleFilterExpanded,
                            onDismissRequest = { onRoleFilterExpandedChange(false) },
                        ) {
                            ThemedDropdownMenuItem(
                                text = { Text(stringResource(R.string.group_filter_role_all)) },
                                onClick = {
                                    onSelectedRoleFilterChange(null)
                                    onRoleFilterExpandedChange(false)
                                },
                            )
                            val roleTitles = (
                                groupRoles.map { it.title.ifBlank { it.name } } +
                                    membersState.members.map { it.title }
                                ).filter { it.isNotBlank() }.distinct().sorted()
                            roleTitles.forEach { roleLabel ->
                                ThemedDropdownMenuItem(
                                    text = { Text(roleLabel) },
                                    onClick = {
                                        onSelectedRoleFilterChange(roleLabel)
                                        onRoleFilterExpandedChange(false)
                                    },
                                )
                            }
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .worldTextInputFocus(host.worldInput)
                    .testTag("group_member_search_input"),
            )
        }
    }

    if (modals.ejectError != null) {
        item(key = "grp_eject_error") {
            ThemedInlineStatusText(
                text = modals.ejectError.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                liveRegionMode = LiveRegionMode.Assertive,
                modifier = Modifier.testTag("group_eject_error"),
            )
        }
    }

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
            val (resolvedName, profileNameArg) = resolveGroupMemberTargetNames(
                knownNames[member.agentId],
            )
            val roleDisplay = member.title.ifBlank {
                if (member.isOwner) stringResource(R.string.group_member_owner_badge) else "—"
            }
            val statusDisplay = member.onlineStatus.ifBlank {
                stringResource(R.string.group_member_status_unknown)
            }
            val isSelfMember = member.agentId == host.session.selfId
            val isFriendMember = member.agentId in friendIds
            val canEjectThisMember = canEject && !member.isOwner && member.agentId != host.session.selfId
            val canBanThisMember = canBanAccess &&
                banListState.capAvailable &&
                !member.isOwner &&
                member.agentId != host.session.selfId
            val canAssignRolesToMember = canManageMemberRoles
            GroupMemberCard(
                agentId = member.agentId,
                displayName = resolvedName,
                subtitle = "$roleDisplay · $statusDisplay",
                isSelf = isSelfMember,
                isFriend = isFriendMember,
                isConnected = isConnected,
                canAssignRoles = canAssignRolesToMember,
                canEject = canEjectThisMember,
                canBan = canBanThisMember,
                onOpenProfile = { host.openProfile(member.agentId, profileNameArg) },
                onSendIm = { host.imTarget.value = member.agentId to resolvedName },
                onOfferTeleport = {
                    val prompt = PendingTeleportPrompt(
                        targetId = member.agentId,
                        recipientName = resolvedName,
                        mode = TeleportMessageMode.OFFER,
                        isFriend = isFriendMember,
                    )
                    modals.pendingTeleportOffer = prompt to { msg ->
                        var failed = false
                        val dispatched = runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = showMemberSnackbar,
                        ) {
                            val _ = runCatching { host.session.offerTeleport(member.agentId, msg) }
                                .onFailure { err ->
                                    if (err is CancellationException || err is IllegalStateException) {
                                        throw err
                                    }
                                    failed = true
                                    val errorText = err.toUserFacingError(
                                        ctx,
                                        fallbackResId = R.string.group_member_teleport_offer_failed,
                                    )
                                    showMemberSnackbar(errorText)
                                }
                        }
                        if (dispatched && !failed) {
                            showMemberSnackbar(
                                ctx.getString(R.string.group_member_teleport_offer_sent, LocaleFormatters.isolateBidi(resolvedName)),
                            )
                        }
                    }
                },
                onAddFriend = {
                    var failed = false
                    val dispatched = runConnectedSessionAction(
                        session = host.session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = showMemberSnackbar,
                    ) {
                        val _ = runCatching { host.session.sendFriendRequest(member.agentId) }
                            .onFailure { err ->
                                if (err is CancellationException || err is IllegalStateException) {
                                    throw err
                                }
                                failed = true
                                val msg = err.toUserFacingError(
                                    ctx,
                                    fallbackResId = R.string.group_member_friend_request_failed,
                                )
                                showMemberSnackbar(msg)
                            }
                    }
                    if (dispatched && !failed) {
                        showMemberSnackbar(
                            ctx.getString(R.string.group_member_friend_request_sent, LocaleFormatters.isolateBidi(resolvedName)),
                        )
                    }
                },
                onAssignRoles = {
                    val _ = runCatching {
                        if (groupRoles.isEmpty()) host.session.requestGroupRoles(current.id)
                        host.session.requestGroupRoleMembers(current.id)
                    }
                    modals.assignRolesTarget = current to member
                },
                onEject = { modals.confirmEject = current to member },
                onBan = { modals.confirmBanTarget = Triple(current, member.agentId, resolvedName) },
            )
        }

        val remainingTotal = maxOf(filteredMembers.size, totalMembersCount)
        if (displayedMembers.size < filteredMembers.size || membersState.loading) {
            item(key = "grp_members_load_more") {
                ThemedButton(
                    onClick = { onVisibleMemberLimitChange(visibleMemberLimit + 20) },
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

private fun LazyListScope.groupDetailAdminTabItems(
    activeTab: GroupDetailTab,
    host: ViewerHost,
    current: GroupInfo,
    groupRoles: List<GroupRoleData>,
    roleMembersMap: Map<UUID, Map<UUID, Set<UUID>>>,
    effectivePowers: Long,
    ownerRoleId: UUID,
    banListState: GroupBanListState,
    canBanAccess: Boolean,
    knownNames: Map<UUID, String>,
    unbanFailedMsg: String,
    parcelsState: GroupParcelsState,
    accountingState: GroupAccountingState,
    totalContributedTier: Int?,
    canViewAccounting: Boolean,
    accountingSubView: GroupAccountingSubView,
    onAccountingSubViewChange: (GroupAccountingSubView) -> Unit,
    accountingInterval: Int,
    onAccountingIntervalChange: (Int) -> Unit,
    landTeleportError: String?,
    onLandTeleportErrorChange: (String?) -> Unit,
    teleportFailedMsg: String,
    landOfflineMsg: String,
    isConnected: Boolean,
    uiScope: CoroutineScope,
    modals: GroupsModalState,
    requestGroupParcelsSafe: () -> Unit,
    requestGroupAccountingSafe: (GroupAccountingSubView, Int) -> Unit,
    rolesLoadState: GroupInlineLoadState,
    onRetryRoles: () -> Unit,
) {
    when (activeTab) {
        GroupDetailTab.ROLES -> {
            groupRolesTabContent(
                roles = groupRoles,
                ownerRoleId = ownerRoleId,
                effectivePowers = effectivePowers,
                onCreateRole = { modals.roleEditorState = current to null },
                onEditRole = { role -> modals.roleEditorState = current to role },
                onDeleteRole = { role -> modals.confirmDeleteRole = current to role },
                rolesLoadState = rolesLoadState,
                onRetryRoles = onRetryRoles,
            )
        }

        GroupDetailTab.BANS -> {
            groupBansTabContent(
                banListState = banListState,
                canBanAccess = canBanAccess,
                knownNames = knownNames,
                actionError = modals.banActionError,
                onRefresh = {
                    modals.banActionError = null
                    val _ = uiScope.launch {
                        val _ = host.session.fetchGroupBanList(current.id)
                    }
                },
                onAddBan = { modals.showAddBanFor = current },
                onUnban = { entry ->
                    modals.banActionError = null
                    val _ = uiScope.launch {
                        val ok = host.session.unbanGroupMembers(current.id, listOf(entry.agentId))
                        if (!ok) modals.banActionError = unbanFailedMsg
                    }
                },
            )
        }

        GroupDetailTab.LAND_AND_MONEY -> {
            groupLandAndMoneyTabContent(
                groupId = current.id,
                personalContribution = current.contribution,
                totalContributed = totalContributedTier,
                parcelsState = parcelsState,
                accountingState = accountingState.copy(currentInterval = accountingInterval),
                canViewAccounting = canViewAccounting,
                activeSubView = accountingSubView,
                onSelectSubView = { subView ->
                    onAccountingSubViewChange(subView)
                    requestGroupAccountingSafe(subView, accountingInterval)
                },
                onSelectInterval = { newInterval ->
                    val clamped = newInterval.coerceAtLeast(0)
                    onAccountingIntervalChange(clamped)
                    requestGroupAccountingSafe(accountingSubView, clamped)
                },
                onApplyContribution = { amount ->
                    var result: GroupContributionResult = GroupContributionResult.NotConnected
                    val dispatched = runConnectedSessionAction(host.session) {
                        result = host.session.setGroupContribution(current.id, amount)
                    }
                    if (dispatched) result else GroupContributionResult.NotConnected
                },
                onTeleportToParcel = { parcel ->
                    onLandTeleportErrorChange(null)
                    val _ = uiScope.launch {
                        val ok = try {
                            host.session.teleportToParcel(parcel)
                        } catch (err: kotlinx.coroutines.CancellationException) {
                            throw err
                        } catch (_: Exception) {
                            false
                        }
                        if (!ok) onLandTeleportErrorChange(teleportFailedMsg)
                    }
                },
                onRefreshParcels = {
                    requestGroupParcelsSafe()
                },
                onRefreshAccounting = {
                    requestGroupAccountingSafe(accountingSubView, accountingInterval)
                },
                teleportError = landTeleportError,
            )
        }

        else -> Unit
    }
}

@Composable
private fun GroupsListAndNoticesView(
    host: ViewerHost,
    groups: List<GroupInfo>,
    activeSessions: Set<UUID>,
    groupChat: Map<UUID, List<GroupChatEntry>>,
    liveNotices: List<GroupNotice>,
    filteredLiveNotices: List<GroupNotice>,
    chatUnread: ChatUnreadState,
    unreadGroupNotices: Map<UUID, Int>,
    activeGroupId: UUID?,
    profiles: Map<UUID, GroupProfile>,
    titlesMap: Map<UUID, List<GroupTitle>>,
    activeSubView: String,
    groupSearchQuery: String,
    onGroupSearchQueryChange: (String) -> Unit,
    groupSortMode: GroupListSortMode,
    onGroupSortModeChange: (GroupListSortMode) -> Unit,
    selectedGroupFilter: UUID?,
    onSelectedGroupFilterIdChange: (String?) -> Unit,
    onSelectGroup: (GroupInfo) -> Unit,
    onOpenGroupRoles: (GroupInfo) -> Unit,
    prefUpdateFailedMsg: String,
    runGroupInlineSessionAction: (String, () -> Unit) -> Unit,
    uiScope: CoroutineScope,
    modals: GroupsModalState,
) {
    val cs = MaterialTheme.colorScheme
    val filteredGroups = remember(
        groups,
        groupSearchQuery,
        groupSortMode,
        activeGroupId,
        activeSessions,
        groupChat,
        liveNotices,
        chatUnread.groupCounts,
        unreadGroupNotices,
        LocalConfiguration.current.locales.toLanguageTags(),
        Locale.getDefault(),
    ) {
        GroupListSortFilter.filterAndSort(
            groups = groups,
            query = groupSearchQuery,
            sortMode = groupSortMode,
            activeGroupId = activeGroupId,
            pinActiveGroup = true,
            activeSessions = activeSessions,
            groupChat = groupChat,
            groupNotices = liveNotices,
            unreadChatCounts = chatUnread.groupCounts,
            unreadNoticeCounts = unreadGroupNotices,
            locale = Locale.getDefault(),
        )
    }
    ResponsiveLazyColumn(
        modifier = Modifier.fillMaxSize(),
        listModifier = Modifier.testTag("groups_screen"),
        maxWidth = 760.dp,
    ) {
        if (groups.isNotEmpty()) {
            item(key = "groups_hdr") {
                GroupsActiveTitleBanner(
                    groups = groups,
                    activeGroupId = activeGroupId,
                    profiles = profiles,
                    titlesMap = titlesMap,
                    onCreateGroup = { modals.showCreateGroup = true },
                    onClearActiveGroup = { host.session.activateGroup(null) },
                )
            }
            item(key = "groups_search_and_sort") {
                GroupSearchAndSortControls(
                    query = groupSearchQuery,
                    onQueryChange = { onGroupSearchQueryChange(it) },
                    sortMode = groupSortMode,
                    onSortModeChange = { onGroupSortModeChange(it) },
                    worldInput = host.worldInput,
                    testTagPrefix = "groups",
                )
            }
            if (filteredGroups.isEmpty()) {
                item(key = "groups_empty_filter") {
                    GroupEmptyFilterState(
                        query = groupSearchQuery,
                        onReset = { onGroupSearchQueryChange("") },
                        testTagPrefix = "groups",
                    )
                }
            } else {
                items(filteredGroups, key = { "group_${it.id}" }) { g ->
                    val isTagActive = g.id == activeGroupId
                    val isChatActive = g.id in activeSessions
                    val groupNoticeCount = liveNotices.count { it.groupId == g.id }
                    GroupListCard(
                        group = g,
                        isTagActive = isTagActive,
                        isChatActive = isChatActive,
                        groupNoticeCount = groupNoticeCount,
                        onSelectGroup = { onSelectGroup(g) },
                        onOpenChat = { host.groupTarget.value = g.id to g.name },
                        onToggleActiveTag = { host.session.activateGroup(if (isTagActive) null else g.id) },
                        onOpenRoles = { onOpenGroupRoles(g) },
                        onToggleNotices = {
                            runGroupInlineSessionAction(prefUpdateFailedMsg) {
                                host.session.setGroupAcceptNotices(
                                    groupId = g.id,
                                    acceptNotices = !g.acceptNotices,
                                    listInProfile = g.listInProfile,
                                )
                            }
                        },
                    )
                }
            }
        }

        item(key = "notices_section_header") {
            Column(verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.social_info_group_notices_count, liveNotices.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.primary,
                )
                if (groups.size > 1 && liveNotices.isNotEmpty()) {
                    ThemedFlowActionRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalSpacing = 6.dp,
                    ) {
                        ThemedChip(
                            selected = selectedGroupFilter == null,
                            onClick = { onSelectedGroupFilterIdChange(null) },
                            label = { Text(stringResource(R.string.social_info_all)) },
                        )
                        groups.forEach { g ->
                            val count = liveNotices.count { it.groupId == g.id }
                            if (count > 0 || selectedGroupFilter == g.id) {
                                ThemedChip(
                                    selected = selectedGroupFilter == g.id,
                                    onClick = {
                                        onSelectedGroupFilterIdChange(if (selectedGroupFilter == g.id) null else g.id.toString())
                                    },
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
                GroupNoticeCard(notice = notice, host = host, exportScope = uiScope, showGroupName = true)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupsActiveTitleBanner(
    groups: List<GroupInfo>,
    activeGroupId: UUID?,
    profiles: Map<UUID, GroupProfile>,
    titlesMap: Map<UUID, List<GroupTitle>>,
    onCreateGroup: () -> Unit,
    onClearActiveGroup: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val spacing = LocalLinkpointLook.current.densityTokens.listSpacing
    val activeGroup = activeGroupId?.let { id -> groups.firstOrNull { it.id == id } }
    val activeGroupName = activeGroup?.name?.ifBlank { null }
        ?: activeGroupId?.let { id -> profiles[id]?.name?.ifBlank { null } }
    val resolvedActiveTitle = activeGroupId?.let { id ->
        titlesMap[id]?.firstOrNull { it.selected }?.title?.ifBlank { null }
            ?: profiles[id]?.memberTitle?.ifBlank { null }
            ?: activeGroupName
            ?: "—"
    }

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("groups_active_title_banner"),
        containerColor = cs.subtleContainerTint(ContainerTone.PRIMARY),
        accentBarColor = cs.primary,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.social_info_active_group_title_tag),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.primary,
                    )
                    if (activeGroupId != null && resolvedActiveTitle != null) {
                        Text(
                            text = resolvedActiveTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("groups_active_title_value"),
                        )
                        Text(
                            text = activeGroupName ?: "—",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("groups_active_group_name"),
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.social_info_active_group_title_none),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("groups_active_title_none"),
                        )
                    }
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.group_action_create_group),
                    icon = Icons.Filled.AddCircleOutline,
                    onClick = onCreateGroup,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_create_button"),
                )
                if (activeGroupId != null) {
                    ThemedHudChip(
                        label = stringResource(R.string.social_info_clear_active_group_tag),
                        icon = Icons.Filled.Badge,
                        onClick = onClearActiveGroup,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("group_clear_active_tag_button"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupListCard(
    group: GroupInfo,
    isTagActive: Boolean,
    isChatActive: Boolean,
    groupNoticeCount: Int,
    onSelectGroup: () -> Unit,
    onOpenChat: () -> Unit,
    onToggleActiveTag: () -> Unit,
    onOpenRoles: () -> Unit,
    onToggleNotices: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val spacing = LocalLinkpointLook.current.densityTokens.listSpacing
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isTagActive) cs.subtleContainerTint(ContainerTone.PRIMARY) else cs.surfaceContainerLow,
        border = BorderStroke(1.dp, if (isTagActive) cs.primary else cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button) { onSelectGroup() }
            .testTag("group_row_${group.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                Icon(
                    imageVector = Icons.Filled.Groups,
                    contentDescription = null,
                    tint = if (isTagActive) cs.primary else cs.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = group.name.ifBlank { "—" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isTagActive) FontWeight.Bold else FontWeight.SemiBold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("group_name_${group.id}"),
                    )
                    val activeTagPrefix = stringResource(R.string.social_info_group_active_tag_prefix)
                    val noticesStatus = stringResource(
                        if (group.acceptNotices) {
                            R.string.social_info_group_receives_notices
                        } else {
                            R.string.social_info_group_notices_off
                        },
                    )
                    val chatActiveSuffix = stringResource(R.string.social_info_group_chat_active_suffix)
                    val noticeCountText = if (groupNoticeCount > 0) {
                        stringResource(
                            R.string.social_info_group_notice_suffix,
                            pluralStringResource(
                                R.plurals.social_info_group_notice_count,
                                groupNoticeCount,
                                groupNoticeCount,
                            ),
                        )
                    } else {
                        ""
                    }
                    val sub = buildString {
                        if (isTagActive) append(activeTagPrefix)
                        append(noticesStatus)
                        if (isChatActive) append(chatActiveSuffix)
                        append(noticeCountText)
                    }
                    Text(sub, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("group_footer_${group.id}"),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                ThemedButton(
                    onClick = onOpenChat,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_open_chat_${group.id}"),
                    variant = ThemedButtonVariant.TONAL,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.social_info_chat))
                }
                ThemedHudChip(
                    label = stringResource(
                        if (isTagActive) {
                            R.string.my_environments_active_badge
                        } else {
                            R.string.social_info_set_tag
                        },
                    ),
                    icon = Icons.Filled.Badge,
                    checked = isTagActive,
                    onClick = onToggleActiveTag,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_activate_tag_${group.id}"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.social_info_group_action_roles),
                    icon = Icons.Filled.Shield,
                    onClick = onOpenRoles,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_open_roles_${group.id}"),
                )
                ThemedHudChip(
                    label = stringResource(
                        if (group.acceptNotices) {
                            R.string.social_info_group_notices_on
                        } else {
                            R.string.social_info_group_notices_muted
                        },
                    ),
                    icon = if (group.acceptNotices) {
                        Icons.Filled.Notifications
                    } else {
                        Icons.Filled.NotificationsOff
                    },
                    checked = group.acceptNotices,
                    onClick = onToggleNotices,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_toggle_notices_${group.id}"),
                )
            }
        }
    }
}

@Composable
private fun GroupsDialogsHost(
    host: ViewerHost,
    profiles: Map<UUID, GroupProfile>,
    rolesMap: Map<UUID, List<GroupRoleData>>,
    roleMembersMap: Map<UUID, Map<UUID, Set<UUID>>>,
    membersMap: Map<UUID, GroupMembersState>,
    knownNames: Map<UUID, String>,
    isConnected: Boolean,
    disconnectedMsg: String,
    uiScope: CoroutineScope,
    modals: GroupsModalState,
    onClearSelectedGroup: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    modals.confirmLeave?.let { grp ->
        ThemedDialog(
            title = stringResource(R.string.social_info_leave_group, LocaleFormatters.isolateBidi(grp.name)),
            onDismissRequest = { modals.confirmLeave = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        host.session.leaveGroup(grp.id)
                        modals.confirmLeave = null
                        onClearSelectedGroup()
                    },
                ) { Text(stringResource(R.string.social_chat_leave)) }
            },
            dismissButton = {
                ThemedButton(onClick = { modals.confirmLeave = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(stringResource(R.string.social_info_you_will_forfeit_your_group))
        }
    }

    modals.showPostNoticeFor?.let { grp ->
        PostGroupNoticeDialog(
            host = host,
            group = grp,
            onDismiss = { modals.showPostNoticeFor = null },
        )
    }

    modals.showInviteFor?.let { grp ->
        InviteGroupMemberDialog(
            host = host,
            group = grp,
            roles = rolesMap[grp.id].orEmpty(),
            onDismiss = { modals.showInviteFor = null },
        )
    }

    modals.confirmEject?.let { (grp, member) ->
        val memberName = knownNames[member.agentId]?.ifBlank { null } ?: member.agentId.toString().take(8)
        val failedCopy = stringResource(R.string.group_eject_failed)
        ThemedDialog(
            title = stringResource(R.string.group_eject_confirm_title, LocaleFormatters.isolateBidi(memberName)),
            onDismissRequest = { modals.confirmEject = null },
            confirmButton = {
                ThemedButton(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    onClick = {
                        modals.confirmEject = null
                        modals.ejectError = null
                        uiScope.launch {
                            val ok = runCatching {
                                host.session.ejectGroupMember(grp.id, member.agentId)
                            }.getOrDefault(false)
                            if (!ok) {
                                modals.ejectError = failedCopy
                            }
                        }
                    },
                ) { Text(stringResource(R.string.group_eject_confirm_action)) }
            },
            dismissButton = {
                ThemedButton(onClick = { modals.confirmEject = null }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.action_cancel)) }
            },
        ) {
            Text(
                stringResource(
                    R.string.group_eject_confirm_body,
                    LocaleFormatters.isolateBidi(memberName),
                    LocaleFormatters.isolateBidi(grp.name),
                ),
            )
        }
    }

    if (modals.showCreateGroup) {
        CreateGroupDialog(
            host = host,
            onDismiss = { modals.showCreateGroup = false },
        )
    }

    modals.pendingTeleportOffer?.let { (prompt, onSend) ->
        HostTeleportMessageDialog(
            host = host,
            prompt = prompt,
            onConfirm = { msg ->
                modals.pendingTeleportOffer = null
                onSend(msg)
            },
            onDismiss = { modals.pendingTeleportOffer = null },
        )
    }

    modals.showEditInfoFor?.let { grp ->
        EditGroupInfoDialog(
            host = host,
            group = grp,
            profile = profiles[grp.id],
            onDismiss = { modals.showEditInfoFor = null },
        )
    }

    modals.roleEditorState?.let { (grp, existingRole) ->
        val grpProfile = profiles[grp.id]
        val grpPowers = grp.groupPowers or (grpProfile?.powersMask ?: 0L)
        val grpOwnerRole = grpProfile?.ownerRole ?: Messages.NULL_UUID
        RoleEditorDialog(
            host = host,
            groupId = grp.id,
            existingRole = existingRole,
            isOwnersRole = existingRole != null && grpOwnerRole != Messages.NULL_UUID && existingRole.roleId == grpOwnerRole,
            effectivePowers = grpPowers,
            onDismiss = { modals.roleEditorState = null },
        )
    }

    modals.confirmDeleteRole?.let { (grp, role) ->
        val grpOwnerRole = profiles[grp.id]?.ownerRole ?: Messages.NULL_UUID
        val deleteRoleRejectedMsg = stringResource(R.string.group_role_delete_rejected)
        val deleteRoleFailedMsg = stringResource(R.string.group_role_delete_failed)
        DeleteRoleConfirmDialog(
            role = role,
            groupName = grp.name.ifBlank { "—" },
            isConnected = isConnected,
            onConfirm = {
                var errorMsg: String? = null
                var deleted = false
                val dispatched = try {
                    runConnectedSessionAction(
                        session = host.session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { errorMsg = it },
                    ) {
                        deleted = host.session.deleteGroupRole(grp.id, role.roleId, grpOwnerRole)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    errorMsg = e.toUserFacingError(ctx, fallbackMessage = deleteRoleFailedMsg)
                    false
                }
                when {
                    !dispatched -> errorMsg ?: disconnectedMsg
                    !deleted -> deleteRoleRejectedMsg
                    else -> null
                }
            },
            onDismiss = { modals.confirmDeleteRole = null },
        )
    }

    modals.assignRolesTarget?.let { (grp, member) ->
        val grpProfile = profiles[grp.id]
        val grpPowers = grp.groupPowers or (grpProfile?.powersMask ?: 0L)
        val grpOwnerRole = grpProfile?.ownerRole ?: Messages.NULL_UUID
        val memberName = knownNames[member.agentId]?.ifBlank { null } ?: member.agentId.toString().take(8)
        val assigned = roleMembersMap[grp.id]?.get(member.agentId).orEmpty()
        val assignRolesRejectedMsg = stringResource(R.string.group_assign_roles_rejected)
        val assignRolesFailedMsg = stringResource(R.string.group_assign_roles_failed)
        AssignMemberRolesDialog(
            member = member,
            memberName = memberName,
            roles = rolesMap[grp.id].orEmpty(),
            initialAssignedRoleIds = assigned,
            ownerRoleId = grpOwnerRole,
            selfId = host.session.selfId ?: Messages.NULL_UUID,
            effectivePowers = grpPowers,
            isConnected = isConnected,
            onSave = { addIds, removeIds ->
                var errorMsg: String? = null
                var applied = false
                val dispatched = try {
                    runConnectedSessionAction(
                        session = host.session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { errorMsg = it },
                    ) {
                        applied = host.session.updateMemberRoles(
                            groupId = grp.id,
                            memberId = member.agentId,
                            addRoleIds = addIds,
                            removeRoleIds = removeIds,
                            ownerRoleId = grpOwnerRole,
                            targetIsOwner = member.isOwner,
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    errorMsg = e.toUserFacingError(ctx, fallbackMessage = assignRolesFailedMsg)
                    false
                }
                when {
                    !dispatched -> errorMsg ?: disconnectedMsg
                    !applied -> assignRolesRejectedMsg
                    else -> null
                }
            },
            onDismiss = { modals.assignRolesTarget = null },
        )
    }

    modals.showAddBanFor?.let { grp ->
        val ownerIds = membersMap[grp.id]?.members?.filter { it.isOwner }?.map { it.agentId }.orEmpty().toSet()
        BanResidentDialog(
            host = host,
            knownNames = knownNames,
            protectedIds = ownerIds + setOfNotNull(host.session.selfId),
            onSelectResident = { targetId, targetName ->
                modals.showAddBanFor = null
                modals.confirmBanTarget = Triple(grp, targetId, targetName)
            },
            onDismiss = { modals.showAddBanFor = null },
        )
    }

    modals.confirmBanTarget?.let { (grp, targetId, targetName) ->
        val banFailedCopy = stringResource(R.string.group_ban_failed)
        val ownerIds = membersMap[grp.id]?.members?.filter { it.isOwner }?.map { it.agentId }.orEmpty().toSet()
        BanConfirmDialog(
            targetName = targetName,
            groupName = grp.name.ifBlank { "—" },
            onConfirm = {
                modals.confirmBanTarget = null
                modals.banActionError = null
                val _ = uiScope.launch {
                    val ok = host.session.banGroupMembers(
                        groupId = grp.id,
                        agentIds = listOf(targetId),
                        protectedOwnerIds = ownerIds,
                    )
                    if (!ok) {
                        modals.banActionError = banFailedCopy
                    }
                }
            },
            onDismiss = { modals.confirmBanTarget = null },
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
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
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
                    horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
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
    ThemedSwitchRow(
        title = label,
        summary = description,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
    )
}

@Composable
internal fun GroupChatSilencePreferenceRow(
    groupName: String,
    activeRule: GroupSilenceRule?,
    nowMs: Long,
    onSilence: (GroupSilenceDuration) -> Unit,
    onUnmute: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val statusText = when (activeRule) {
        null -> stringResource(R.string.group_pref_mute_status_active)

        GroupSilenceRule.Indefinite -> stringResource(R.string.group_pref_mute_status_indefinite)

        GroupSilenceRule.UntilRelog -> stringResource(R.string.group_pref_mute_status_until_relog)

        is GroupSilenceRule.SnoozedUntil -> {
            val mins = GroupChatSilenceState.remainingMinutes(activeRule.expiresAtMs, nowMs)
            pluralStringResource(R.plurals.group_pref_mute_status_snoozed, mins, mins)
        }
    }
    val rowCd = stringResource(R.string.group_pref_mute_chat_cd, LocaleFormatters.isolateBidi(groupName))
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .audioClickable(role = Role.Button) { menuExpanded = true }
                .semantics(mergeDescendants = true) { contentDescription = "$rowCd, $statusText" }
                .padding(vertical = 6.dp)
                .testTag("group_pref_mute_selector"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.group_pref_mute_chat),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeRule != null) cs.primary else cs.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (activeRule != null) Icons.Filled.NotificationsOff else Icons.Filled.Notifications,
                contentDescription = null,
                tint = if (activeRule != null) cs.primary else cs.onSurfaceVariant,
            )
        }
        ThemedDropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (activeRule != null) {
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(R.string.group_mute_option_unmute)) },
                    onClick = {
                        menuExpanded = false
                        onUnmute()
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_pref_mute_option_unmute"),
                )
            }
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_15m)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.FIFTEEN_MINUTES)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_pref_mute_option_15m"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_1h)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.ONE_HOUR)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_pref_mute_option_1h"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_until_relog)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.UNTIL_RELOG)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_pref_mute_option_until_relog"),
            )
            ThemedDropdownMenuItem(
                text = { Text(stringResource(R.string.group_mute_option_indefinite)) },
                onClick = {
                    menuExpanded = false
                    onSilence(GroupSilenceDuration.INDEFINITE)
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_pref_mute_option_indefinite"),
            )
        }
    }
}

internal fun resolveGroupMemberTargetNames(knownName: String?): Pair<String, String> {
    val normalized = knownName?.ifBlank { null }
    val displayName = normalized ?: "—"
    val profileNameArg = normalized.orEmpty()
    return displayName to profileNameArg
}

@Composable
internal fun GroupMemberCard(
    agentId: UUID,
    displayName: String,
    subtitle: String,
    isSelf: Boolean,
    isFriend: Boolean,
    isConnected: Boolean,
    canAssignRoles: Boolean,
    canEject: Boolean,
    canBan: Boolean,
    onOpenProfile: () -> Unit,
    onSendIm: () -> Unit,
    onOfferTeleport: () -> Unit,
    onAddFriend: () -> Unit,
    onAssignRoles: () -> Unit,
    onEject: () -> Unit,
    onBan: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val hasOfficerActions = canAssignRoles || canEject || canBan
    val initials = remember(displayName) {
        val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
            parts.size == 1 && parts[0] != "—" -> parts[0].take(2).uppercase()
            else -> "?"
        }
    }
    ThemedCard(
        onClick = onOpenProfile,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("group_member_card_$agentId"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.sectionSpacing),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(cs.secondaryContainer, LocalLinkpointLook.current.badgeShape),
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
            Box {
                ThemedIconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("group_member_menu_btn_$agentId"),
                ) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.group_member_actions_cd),
                    )
                }
                ThemedDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    ThemedDropdownMenuItem(
                        text = { Text(stringResource(R.string.group_member_action_view_profile)) },
                        onClick = {
                            menuExpanded = false
                            onOpenProfile()
                        },
                        modifier = Modifier.testTag("group_member_action_view_profile_$agentId"),
                    )
                    if (!isSelf) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.group_member_action_send_im)) },
                            onClick = {
                                menuExpanded = false
                                onSendIm()
                            },
                            modifier = Modifier.testTag("group_member_action_send_im_$agentId"),
                        )
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.social_people_offer_teleport)) },
                            enabled = isConnected,
                            onClick = {
                                menuExpanded = false
                                onOfferTeleport()
                            },
                            modifier = Modifier.testTag("group_member_action_offer_teleport_$agentId"),
                        )
                        if (!isFriend) {
                            ThemedDropdownMenuItem(
                                text = { Text(stringResource(R.string.social_profile_extras_add_friend)) },
                                enabled = isConnected,
                                onClick = {
                                    menuExpanded = false
                                    onAddFriend()
                                },
                                modifier = Modifier.testTag("group_member_action_add_friend_$agentId"),
                            )
                        }
                    }
                    if (hasOfficerActions) {
                        HorizontalDivider(
                            modifier = Modifier.testTag("group_member_menu_divider_$agentId"),
                            color = cs.outlineVariant.copy(alpha = 0.6f),
                        )
                    }
                    if (canAssignRoles) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.group_action_assign_roles)) },
                            onClick = {
                                menuExpanded = false
                                onAssignRoles()
                            },
                            modifier = Modifier.testTag("group_member_action_assign_roles_$agentId"),
                        )
                    }
                    if (canEject) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.group_action_eject), color = cs.error) },
                            onClick = {
                                menuExpanded = false
                                onEject()
                            },
                            modifier = Modifier.testTag("group_member_action_eject_$agentId"),
                        )
                    }
                    if (canBan) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.group_action_ban), color = cs.error) },
                            onClick = {
                                menuExpanded = false
                                onBan()
                            },
                            modifier = Modifier.testTag("group_member_action_ban_$agentId"),
                        )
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
    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    PostGroupNoticeDialogContent(
        inv = inv,
        isConnected = isConnected,
        onSendNotice = { subject, body, attachment ->
            var disconnectedError: String? = null
            val dispatched = try {
                runConnectedSessionAction(
                    session = host.session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { disconnectedError = it },
                ) {
                    host.session.sendGroupNotice(
                        groupId = group.id,
                        subject = subject,
                        body = body,
                        attachment = attachment,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                return@PostGroupNoticeDialogContent Result.failure(e)
            }
            if (dispatched) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException(disconnectedError ?: disconnectedMsg))
            }
        },
        onDismiss = onDismiss,
        inputModifier = Modifier.worldTextInputFocus(host.worldInput),
        attachmentPickerSheet = { onSelectItem, onDismissPicker ->
            GroupNoticeAttachmentPickerSheet(
                host = host,
                onSelectItem = onSelectItem,
                onDismiss = onDismissPicker,
            )
        },
    )
}

@Composable
internal fun PostGroupNoticeDialogContent(
    inv: InventoryState,
    onSendNotice: (subject: String, body: String, attachment: InventoryItem?) -> Result<Unit>,
    onDismiss: () -> Unit,
    attachmentPickerSheet: @Composable (
        onSelectItem: (InventoryItem) -> Unit,
        onDismissPicker: () -> Unit,
    ) -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    isConnected: Boolean = true,
) {
    val hasAttachableItems = remember(inv.rootId, inv.folders, inv.items) {
        inv.rootId != null || inv.folders.isNotEmpty() || inv.items.values.any { it.isNotEmpty() }
    }
    var subject by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var selectedItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var fallbackSelectedItem by remember { mutableStateOf<InventoryItem?>(null) }
    val selectedItem = remember(selectedItemId, inv.items, fallbackSelectedItem) {
        val parsedId = selectedItemId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: return@remember null
        inv.items.values.asSequence().flatten().firstOrNull { it.id == parsedId }
            ?: fallbackSelectedItem?.takeIf { it.id == parsedId }
    }
    var pickerExpanded by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val hasUnsavedDraft = subject.isNotEmpty() || body.isNotEmpty() || selectedItemId != null
    val emptySubjectMsg = stringResource(R.string.group_post_notice_empty_subject)
    val sendFailedMsg = stringResource(R.string.group_post_notice_send_failed)
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme

    ThemedDialog(
        title = stringResource(R.string.group_post_notice_title),
        onDismissRequest = onDismiss,
        canDismiss = !hasUnsavedDraft,
        onDismissBlocked = { showDiscardConfirm = true },
        scrollableBody = false,
        modifier = modifier,
        confirmButton = {
            ThemedButton(
                onClick = {
                    if (subject.trim().isEmpty()) {
                        validationError = emptySubjectMsg
                    } else if (!isConnected) {
                        // Preserve the draft and surface the reconnecting copy directly;
                        // routing it through Result/toUserFacingError classified the
                        // localized message as a generic send failure.
                        validationError = disconnectedMsg
                    } else {
                        validationError = null
                        onSendNotice(subject, body, selectedItem).fold(
                            onSuccess = { onDismiss() },
                            onFailure = { error ->
                                validationError = if (error.message == disconnectedMsg) {
                                    disconnectedMsg
                                } else {
                                    error.toUserFacingError(ctx, fallbackMessage = sendFailedMsg)
                                }
                            },
                        )
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_post_notice_send"),
            ) { Text(stringResource(R.string.group_post_notice_send)) }
        },
        dismissButton = {
            ThemedButton(
                onClick = { if (hasUnsavedDraft) showDiscardConfirm = true else onDismiss() },
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_post_notice_cancel"),
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "group_post_notice_reconnecting_banner")
            }
            ThemedTextField(
                value = subject,
                onValueChange = {
                    subject = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.group_post_notice_subject)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(inputModifier)
                    .testTag("group_post_notice_subject"),
            )
            ThemedTextField(
                value = body,
                onValueChange = {
                    body = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.group_post_notice_body)) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(inputModifier)
                    .testTag("group_post_notice_body"),
            )
            Text(
                text = stringResource(R.string.group_post_notice_attachment_label),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                selectedItem?.let { item ->
                    Icon(
                        imageVector = sharePickerIconForAssetType(item.assetType),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = selectedItem?.name ?: stringResource(R.string.group_post_notice_attachment_none),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("group_post_notice_attachment_name"),
                )
                if (selectedItem != null) {
                    ThemedButton(
                        onClick = {
                            selectedItemId = null
                            fallbackSelectedItem = null
                            validationError = null
                        },
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("group_post_notice_clear_attachment"),
                    ) {
                        Text(stringResource(R.string.group_post_notice_clear_attachment))
                    }
                }
                ThemedButton(
                    onClick = { pickerExpanded = true },
                    enabled = hasAttachableItems,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("group_post_notice_pick_attachment"),
                ) {
                    Icon(Icons.Filled.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.group_post_notice_pick_attachment))
                }
            }
            if (!hasAttachableItems) {
                Text(
                    text = stringResource(R.string.group_post_notice_no_items),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            if (validationError != null) {
                ThemedInlineStatusText(
                    text = validationError.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.error,
                    liveRegionMode = LiveRegionMode.Polite,
                    modifier = Modifier.testTag("group_post_notice_error"),
                )
            }
        }
    }

    if (pickerExpanded) {
        attachmentPickerSheet(
            { item ->
                selectedItemId = item.id.toString()
                fallbackSelectedItem = item
                validationError = null
                pickerExpanded = false
            },
            { pickerExpanded = false },
        )
    }

    if (showDiscardConfirm) {
        app.linkpoint.viewer.ui.components.ConfirmDiscardChangesDialog(
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
            discardTestTag = "group_post_notice_discard_confirm",
            keepEditingTestTag = "group_post_notice_discard_keep_editing",
        )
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
    val connectionState by host.session.state.collectAsState()
    val isConnected = connectionState == ConnectionState.CONNECTED
    var searchQuery by remember { mutableStateOf("") }
    var selectedInvitee by remember { mutableStateOf<Pair<UUID, String>?>(null) }
    var selectedRoleId by remember { mutableStateOf(Messages.NULL_UUID) }
    var roleMenuExpanded by remember { mutableStateOf(false) }
    var submitError by remember { mutableStateOf<String?>(null) }
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val inviteFailedMsg = stringResource(R.string.group_invite_failed)
    val ctx = LocalContext.current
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
                    submitError = null
                    val succeeded = try {
                        runConnectedSessionAction(
                            session = host.session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = { submitError = it },
                        ) {
                            host.session.inviteGroupMember(
                                groupId = group.id,
                                inviteeId = target.first,
                                roleId = selectedRoleId,
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        submitError = e.toUserFacingError(ctx, fallbackMessage = inviteFailedMsg)
                        false
                    }
                    if (succeeded) {
                        onDismiss()
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("group_invite_send_button"),
            ) { Text(stringResource(R.string.group_invite_send)) }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(testTag = "group_invite_reconnecting_banner")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                ThemedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        submitError = null
                    },
                    label = { Text(stringResource(R.string.group_invite_search_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .worldTextInputFocus(host.worldInput)
                        .testTag("group_invite_search_input"),
                )
                ThemedButton(
                    onClick = {
                        if (searchQuery.trim().length >= 2) {
                            submitError = null
                            val _ = runConnectedSessionAction(
                                session = host.session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { submitError = it },
                            ) {
                                host.session.searchPeople(searchQuery.trim())
                            }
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
                    ThemedDropdownMenu(
                        expanded = roleMenuExpanded,
                        onDismissRequest = { roleMenuExpanded = false },
                    ) {
                        ThemedDropdownMenuItem(
                            text = { Text(stringResource(R.string.group_invite_role_everyone)) },
                            onClick = {
                                selectedRoleId = Messages.NULL_UUID
                                roleMenuExpanded = false
                            },
                        )
                        roles.filter { it.roleId != Messages.NULL_UUID }.forEach { role ->
                            ThemedDropdownMenuItem(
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
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    candidates.forEach { (id, name) ->
                        val isSelected = selectedInvitee?.first == id
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = if (isSelected) cs.subtleContainerTint(ContainerTone.PRIMARY) else cs.surfaceContainerLow,
                            border = BorderStroke(1.dp, if (isSelected) cs.primary else cs.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("group_invite_candidate_$id")
                                .audioSelectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        selectedInvitee = id to name
                                        submitError = null
                                    },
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
            if (submitError != null) {
                ThemedInlineStatusText(
                    text = submitError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    liveRegionMode = LiveRegionMode.Assertive,
                    modifier = Modifier.testTag("group_invite_error"),
                )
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
    exportScope: CoroutineScope,
    showGroupName: Boolean = true,
) {
    val ctx = LocalContext.current
    val hostSnack = LocalSnackbarHostState.current
    var isExportingIcs by remember(notice.id) { mutableStateOf(false) }
    var exportError by remember(notice.id) { mutableStateOf<String?>(null) }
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
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = notice.subject.ifBlank { stringResource(R.string.social_info_group_notice_fallback) },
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
                        verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                        ) {
                            Icon(Icons.Filled.AttachFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            val itemTitle = notice.attachmentName ?: notice.attachmentTypeLabel
                                ?: stringResource(R.string.social_notice_attachment_fallback)
                            val typeTag = notice.attachmentTypeLabel
                                ?: stringResource(R.string.social_notice_item_fallback)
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
                            Row(horizontalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing)) {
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

            val activeGridScope by host.activeGridCacheKey.collectAsState()
            val reminders by remember(ctx, activeGridScope) {
                EventReminderStore.observe(ctx, gridScope = activeGridScope)
            }.collectAsState()
            var noticeReminderDraft by remember(notice.id, activeGridScope) { mutableStateOf<CalendarEventDraft?>(null) }
            var noticeReminderFeedback by remember(notice.id, activeGridScope) { mutableStateOf<String?>(null) }
            var showExactAlarmSettingsAction by remember(notice.id, activeGridScope) { mutableStateOf(false) }
            val expectedNoticeReminderId = EventCalendarIntents.groupNoticeReminderId(notice.id, activeGridScope)
            val existingNoticeReminder = reminders.firstOrNull {
                it.id == expectedNoticeReminderId || it.id == "notice_${notice.id}"
            }
            val reminderScheduledMsg = stringResource(R.string.event_reminder_scheduled_feedback)
            val reminderApproximateMsg = stringResource(R.string.event_reminder_scheduled_approximate_feedback)
            val reminderCanceledMsg = stringResource(R.string.event_reminder_canceled_feedback)
            val reminderPermDeniedMsg = stringResource(R.string.event_reminder_permission_denied_notice)

            noticeReminderFeedback?.let { feedback ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
                ) {
                    Text(
                        text = feedback,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("notice_reminder_feedback_${notice.id}"),
                    )
                    if (showExactAlarmSettingsAction) {
                        ThemedButton(
                            onClick = { val _ = EventReminderScheduler.openExactAlarmSettings(ctx) },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("notice_exact_alarm_settings_button_${notice.id}"),
                        ) {
                            Text(stringResource(R.string.event_reminder_exact_alarm_settings_action))
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(LocalLinkpointLook.current.densityTokens.listSpacing),
            ) {
                val onExportIcs: () -> Unit = {
                    if (!isExportingIcs) {
                        isExportingIcs = true
                        exportError = null
                        val event = Ics.fromGroupNotice(notice, defaultZone = ZoneId.systemDefault())
                        val icsContent = Ics.build(event)
                        val fileName = Ics.fileName(event.summary)
                        exportScope.launch {
                            try {
                                val result = shareCalendarIcs(ctx, fileName, icsContent)
                                val _ =
                                    result.onFailure {
                                        val msg = "Unable to share calendar event on this device."
                                        exportError = msg
                                        hostSnack?.showSnackbar(msg)
                                    }
                            } finally {
                                isExportingIcs = false
                            }
                        }
                    }
                }
                if (isEventLike) {
                    ThemedButton(
                        onClick = {
                            val draft = EventCalendarIntents.fromGroupNotice(
                                notice = notice,
                                defaultZone = ZoneId.systemDefault(),
                                gridScope = activeGridScope,
                            )
                            exportScope.launch {
                                val _ = EventCalendarIntents.openNativeCalendarOrFallbackIcs(ctx, draft)
                            }
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("notice_save_calendar_${notice.id}"),
                        variant = ThemedButtonVariant.TONAL,
                    ) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.event_action_save_to_calendar))
                    }
                    ThemedButton(
                        onClick = {
                            noticeReminderDraft = EventCalendarIntents.fromGroupNotice(
                                notice = notice,
                                defaultZone = ZoneId.systemDefault(),
                                gridScope = activeGridScope,
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("notice_remind_me_${notice.id}"),
                        selected = existingNoticeReminder != null,
                        variant = if (existingNoticeReminder != null) {
                            ThemedButtonVariant.PRIMARY
                        } else {
                            ThemedButtonVariant.OUTLINED
                        },
                    ) {
                        Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                if (existingNoticeReminder != null) {
                                    R.string.event_action_reminder_set
                                } else {
                                    R.string.event_action_remind_me
                                },
                            ),
                        )
                    }
                    ThemedButton(
                        onClick = onExportIcs,
                        enabled = !isExportingIcs,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("notice_export_ics_${notice.id}"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.social_info_add_event_ics))
                    }
                } else {
                    ThemedButton(
                        onClick = onExportIcs,
                        enabled = !isExportingIcs,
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
            exportError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.linkpointAssertiveAlert().testTag("notice_export_ics_error_${notice.id}"),
                )
            }

            noticeReminderDraft?.let { draft ->
                EventReminderPickerDialog(
                    draft = draft,
                    existingReminder = existingNoticeReminder,
                    onSelectLeadTime = { lead ->
                        val reminder = ScheduledEventReminder.fromDraft(draft, lead)
                        val usedExact = EventReminderScheduler.scheduleReminder(ctx, reminder)
                        val feedback = resolveReminderScheduleFeedback(
                            usedExactAlarm = usedExact,
                            hasNotificationPermission = EventReminderScheduler.hasNotificationPermission(ctx),
                            exactScheduledMessage = reminderScheduledMsg,
                            approximateScheduledMessage = reminderApproximateMsg,
                            permissionDeniedMessage = reminderPermDeniedMsg,
                        )
                        noticeReminderFeedback = feedback.message
                        showExactAlarmSettingsAction = feedback.showExactAlarmSettingsAction
                        noticeReminderDraft = null
                    },
                    onCancelReminder = {
                        EventReminderScheduler.cancelReminder(ctx, draft.id)
                        noticeReminderFeedback = reminderCanceledMsg
                        showExactAlarmSettingsAction = false
                        noticeReminderDraft = null
                    },
                    onDismiss = { noticeReminderDraft = null },
                )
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

private fun formatInventorySheetDetail(
    ctx: android.content.Context,
    detail: String?,
    isLibraryItem: Boolean,
    @androidx.annotation.StringRes fallbackRes: Int,
    itemName: String,
): String = detail?.takeIf { isLibraryItem && it.isNotBlank() } ?: ctx.getString(fallbackRes, itemName)
