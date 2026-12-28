package app.linkpoint.viewer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCheckbox
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSelectionActionBar
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID

/**
 * Theme-matched Gestures Manager: master gestures enable switch, off-main-thread inline search,
 * filter & sort chips (All / Active only, A–Z / Active first), long-press multi-select with
 * contextual bulk Activate/Deactivate bar, 1-tap Play/Edit, and New Gesture creation.
 */
@Composable
fun GesturesScreen(host: ViewerHost) {
    val activeGestures by host.session.activeGestures.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    val gesturesEnabled by host.gesturesEnabled.collectAsState()
    val targetGestureFolderId = remember(inv) { GestureEditorLogic.resolveTargetGestureFolderId(inv) }

    var creatingGestureFolderId by remember { mutableStateOf<UUID?>(null) }
    var editingGestureTarget by remember { mutableStateOf<GestureEditorTarget?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }

    // Fetch the Gestures system folder (typeDefault == 21) automatically when opened.
    LaunchedEffect(inv.folders.size) {
        val gestureFolder = inv.personalSystemFolderId(21)
        if (gestureFolder != null && gestureFolder !in inv.loaded) {
            try {
                host.session.fetchInventoryFolder(gestureFolder)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort folder load; existing gestures remain usable.
            }
        }
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    var inventoryGestures by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedGestures by remember { mutableStateOf(false) }
    LaunchedEffect(inv.items, activeLocaleTags, defaultLocale) {
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = false,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedGestures,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        inventoryGestures = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
            items = inv.items,
            assetType = InventoryActionLogic.ASSET_GESTURE,
            dispatcher = Dispatchers.Default,
            locale = defaultLocale,
        )
        hasLoadedGestures = true
    }

    GesturesScreenContent(
        activeGestures = activeGestures,
        inventoryGestures = inventoryGestures,
        isCrawling = crawlProgress.isCrawling,
        gesturesEnabled = gesturesEnabled,
        canCreateGesture = targetGestureFolderId != null,
        actionError = actionError,
        onDismissActionError = { actionError = null },
        onSetGesturesEnabled = { host.setGesturesEnabled(it) },
        onNewGesture = { targetGestureFolderId?.let { creatingGestureFolderId = it } },
        onPlayActive = { gesture ->
            runCatching { host.session.playGesture(gesture) }
                .onFailure { actionError = it.message }
        },
        onPlayInventory = { item ->
            runCatching { host.session.playGestureItem(item) }
                .onFailure { actionError = it.message }
        },
        onEditActive = { gesture, displayName ->
            val cached = inv.findItem(gesture.itemId)
            editingGestureTarget = if (cached != null) {
                GestureEditorTarget.Item(cached)
            } else {
                GestureEditorTarget.ActiveItem(
                    itemId = gesture.itemId,
                    displayName = displayName,
                    assetId = gesture.assetId,
                )
            }
        },
        onEditInventory = { item ->
            editingGestureTarget = GestureEditorTarget.Item(item)
        },
        onActivateSingle = { item ->
            runCatching { host.session.activateGesture(item) }
                .onFailure { actionError = it.message }
        },
        onDeactivateSingle = { itemId ->
            runCatching { host.session.deactivateGesture(itemId) }
                .onFailure { actionError = it.message }
        },
        onActivateBatch = { selectedIds ->
            val itemsToActivate = GesturesManagerLogic.resolveItemsForBatchActivation(
                selectedIds = selectedIds,
                inventoryGestures = inventoryGestures,
                fallbackLookup = { id -> inv.findItem(id) },
            )
            if (itemsToActivate.isNotEmpty()) {
                runCatching {
                    val _ = host.session.activateGesturesBatch(itemsToActivate)
                }.onFailure { actionError = it.message }
            }
        },
        onDeactivateBatch = { selectedIds ->
            if (selectedIds.isNotEmpty()) {
                runCatching { host.session.deactivateGesturesBatch(selectedIds) }
                    .onFailure { actionError = it.message }
            }
        },
    )

    creatingGestureFolderId?.let { folderId ->
        GestureEditorDialog(
            host = host,
            mode = GestureEditMode.Create(folderId = folderId),
            onSaved = { creatingGestureFolderId = null },
            onDismiss = { creatingGestureFolderId = null },
        )
    }

    editingGestureTarget?.let { target ->
        GestureEditorLoaderDialog(
            host = host,
            target = target,
            onDismiss = { editingGestureTarget = null },
        )
    }
}

@Composable
internal fun GesturesScreenContent(
    activeGestures: List<ActiveGesture>,
    inventoryGestures: List<InventoryItem>,
    isCrawling: Boolean = false,
    gesturesEnabled: Boolean = true,
    canCreateGesture: Boolean = true,
    actionError: String? = null,
    onDismissActionError: () -> Unit = {},
    onSetGesturesEnabled: (Boolean) -> Unit = {},
    onNewGesture: () -> Unit = {},
    onPlayActive: (ActiveGesture) -> Unit = {},
    onPlayInventory: (InventoryItem) -> Unit = {},
    onEditActive: (ActiveGesture, String) -> Unit = { _, _ -> },
    onEditInventory: (InventoryItem) -> Unit = {},
    onActivateSingle: (InventoryItem) -> Unit = {},
    onDeactivateSingle: (UUID) -> Unit = {},
    onActivateBatch: (Set<UUID>) -> Unit = {},
    onDeactivateBatch: (Set<UUID>) -> Unit = {},
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val activeIds = remember(activeGestures) { activeGestures.map { it.itemId }.toSet() }
    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filterMode by rememberSaveable { mutableStateOf(GestureFilterMode.ALL) }
    var sortOrder by rememberSaveable { mutableStateOf(GestureSortOrder.A_TO_Z) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }

    var lastFilterQuery by remember { mutableStateOf("") }
    var hasFilteredOnce by remember { mutableStateOf(false) }
    var filtered by remember {
        mutableStateOf(
            FilteredGesturesResult(
                activeGestures = activeGestures,
                inventoryGestures = inventoryGestures,
            ),
        )
    }

    LaunchedEffect(
        activeGestures,
        inventoryGestures,
        activeIds,
        searchQuery,
        filterMode,
        sortOrder,
        activeLocaleTags,
        defaultLocale,
    ) {
        val queryChanged = searchQuery != lastFilterQuery
        lastFilterQuery = searchQuery
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = queryChanged,
            isCrawling = isCrawling,
            hasPreviousResult = hasFilteredOnce,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        filtered = GesturesManagerLogic.filterAndSortOffMainThread(
            activeGestures = activeGestures,
            inventoryGestures = inventoryGestures,
            activeIds = activeIds,
            query = searchQuery,
            filterMode = filterMode,
            sortOrder = sortOrder,
            locale = defaultLocale,
            dispatcher = filterDispatcher,
        )
        hasFilteredOnce = true
    }

    val visibleIds = remember(filtered) { filtered.visibleIds }
    val allVisibleSelected = visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }

    val toggleItemSelection: (UUID) -> Unit = { id ->
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    val enterSelectionWith: (UUID) -> Unit = { id ->
        selectionMode = true
        selectedIds = selectedIds + id
    }
    val exitSelection: () -> Unit = {
        selectionMode = false
        selectedIds = emptySet()
    }

    ResponsiveScreenContainer(
        modifier = Modifier.fillMaxSize(),
        maxWidth = 720.dp,
    ) {
        ThemedToolPanel(
            title = stringResource(R.string.world_gestures_title),
            subtitle = pluralStringResource(R.plurals.world_gestures_subtitle, activeGestures.size, activeGestures.size),
            modifier = Modifier.fillMaxSize().testTag("gestures_screen"),
            headerActions = {
                GesturesHeaderActions(
                    gesturesEnabled = gesturesEnabled,
                    selectionMode = selectionMode,
                    canCreateGesture = canCreateGesture,
                    onSetGesturesEnabled = onSetGesturesEnabled,
                    onToggleSelectionMode = {
                        if (selectionMode) exitSelection() else selectionMode = true
                    },
                    onNewGesture = onNewGesture,
                )
            },
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                actionError?.let { err ->
                    LinkpointInlineStatusBanner(
                        feedback = AsyncActionFeedback.Error(err),
                        onDismiss = onDismissActionError,
                        testTag = "gestures_action_error_banner",
                    )
                }

                if (!gesturesEnabled) {
                    ThemedSurface(
                        role = ThemedSurfaceRole.CARD,
                        shape = MaterialTheme.shapes.small,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gestures_disabled_banner"),
                    ) {
                        Text(
                            text = stringResource(R.string.world_gestures_disabled_banner),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                GesturesSearchAndFilterBar(
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    filterMode = filterMode,
                    onFilterModeChange = { filterMode = it },
                    sortOrder = sortOrder,
                    onSortOrderChange = { sortOrder = it },
                )

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "sec_active") {
                        ThemedSectionTitle(
                            stringResource(R.string.world_gestures_active_section, filtered.activeGestures.size),
                        )
                    }
                    if (filtered.activeGestures.isEmpty()) {
                        item(key = "empty_active") {
                            Text(
                                text = if (searchQuery.isNotBlank()) {
                                    stringResource(R.string.world_gestures_no_search_matches, searchQuery.trim())
                                } else {
                                    stringResource(R.string.world_gestures_no_active_gestures_yet_activate)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(filtered.activeGestures, key = { "active_${it.itemId}" }) { g ->
                            ActiveGestureRow(
                                gesture = g,
                                selectionMode = selectionMode,
                                isSelected = g.itemId in selectedIds,
                                onToggleSelection = { toggleItemSelection(g.itemId) },
                                onLongPressSelect = { enterSelectionWith(g.itemId) },
                                onPlay = { onPlayActive(g) },
                                onEdit = { displayName -> onEditActive(g, displayName) },
                                onDeactivate = { onDeactivateSingle(g.itemId) },
                            )
                        }
                    }

                    if (filterMode == GestureFilterMode.ALL) {
                        item(key = "sec_inv") {
                            Spacer(Modifier.height(4.dp))
                            ThemedSectionTitle(
                                stringResource(R.string.world_gestures_inventory_section, filtered.inventoryGestures.size),
                            )
                        }
                        if (filtered.inventoryGestures.isEmpty()) {
                            item(key = "empty_inv") {
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        stringResource(R.string.world_gestures_no_search_matches, searchQuery.trim())
                                    } else {
                                        stringResource(R.string.world_gestures_open_your_gestures_folder_in)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            items(filtered.inventoryGestures, key = { "inv_${it.id}" }) { item ->
                                InventoryGestureRow(
                                    item = item,
                                    isActive = item.id in activeIds,
                                    selectionMode = selectionMode,
                                    isSelected = item.id in selectedIds,
                                    onToggleSelection = { toggleItemSelection(item.id) },
                                    onLongPressSelect = { enterSelectionWith(item.id) },
                                    onPlay = { onPlayInventory(item) },
                                    onEdit = { onEditInventory(item) },
                                    onActivate = { onActivateSingle(item) },
                                    onDeactivate = { onDeactivateSingle(item.id) },
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = selectionMode) {
                    GesturesBulkActionBar(
                        selectedCount = selectedIds.size,
                        hasVisibleItems = visibleIds.isNotEmpty(),
                        allVisibleSelected = allVisibleSelected,
                        onToggleSelectAll = {
                            selectedIds = GesturesManagerLogic.toggleSelectAllVisible(
                                selectedIds = selectedIds,
                                visibleIds = visibleIds,
                            )
                        },
                        onActivate = {
                            val batch = selectedIds
                            onActivateBatch(batch)
                            exitSelection()
                        },
                        onDeactivate = {
                            val batch = selectedIds
                            onDeactivateBatch(batch)
                            exitSelection()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun GesturesHeaderActions(
    gesturesEnabled: Boolean,
    selectionMode: Boolean,
    canCreateGesture: Boolean,
    onSetGesturesEnabled: (Boolean) -> Unit,
    onToggleSelectionMode: () -> Unit,
    onNewGesture: () -> Unit,
) {
    val enabledLabel = stringResource(R.string.world_gestures_enabled_label)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = enabledLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ThemedSwitch(
            checked = gesturesEnabled,
            onCheckedChange = onSetGesturesEnabled,
            modifier = Modifier
                .semantics { contentDescription = enabledLabel }
                .testTag("gestures_master_switch"),
        )
    }
    ThemedButton(
        onClick = onToggleSelectionMode,
        variant = if (selectionMode) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
        selected = selectionMode,
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("gestures_select_toggle_button"),
    ) {
        Text(
            if (selectionMode) {
                stringResource(R.string.world_gestures_done_selecting)
            } else {
                stringResource(R.string.world_gestures_select_action)
            },
        )
    }
    ThemedButton(
        enabled = canCreateGesture,
        onClick = onNewGesture,
        variant = ThemedButtonVariant.TONAL,
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .testTag("gestures_new_button"),
    ) {
        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.world_gesture_editor_new_gesture))
    }
}

@Composable
private fun GesturesSearchAndFilterBar(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    filterMode: GestureFilterMode,
    onFilterModeChange: (GestureFilterMode) -> Unit,
    sortOrder: GestureSortOrder,
    onSortOrderChange: (GestureSortOrder) -> Unit,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    ThemedTextField(
        value = searchQuery,
        onValueChange = onSearchQueryChange,
        placeholder = { Text(stringResource(R.string.world_gestures_search_placeholder)) },
        leadingIcon = {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        },
        trailingIcon = if (searchQuery.isNotEmpty()) {
            {
                ThemedIconButton(
                    onClick = { onSearchQueryChange("") },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("gestures_search_clear"),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.world_gestures_clear_search_cd),
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gestures_search_input"),
    )

    ThemedFlowActionRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalSpacing = 8.dp,
        verticalSpacing = 6.dp,
    ) {
        ThemedChip(
            selected = filterMode == GestureFilterMode.ALL,
            onClick = { onFilterModeChange(GestureFilterMode.ALL) },
            label = { Text(stringResource(R.string.world_gestures_filter_all)) },
            modifier = Modifier.testTag("gestures_filter_all"),
        )
        ThemedChip(
            selected = filterMode == GestureFilterMode.ACTIVE_ONLY,
            onClick = { onFilterModeChange(GestureFilterMode.ACTIVE_ONLY) },
            leadingIcon = if (filterMode == GestureFilterMode.ACTIVE_ONLY) {
                {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else {
                null
            },
            label = { Text(stringResource(R.string.world_gestures_filter_active_only)) },
            modifier = Modifier.testTag("gestures_filter_active_only"),
        )
        Box {
            val sortLabel = when (sortOrder) {
                GestureSortOrder.A_TO_Z -> stringResource(R.string.world_gestures_sort_az)
                GestureSortOrder.ACTIVE_FIRST -> stringResource(R.string.world_gestures_sort_active_first)
            }
            ThemedChip(
                onClick = { sortMenuExpanded = true },
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(stringResource(R.string.world_gestures_sort_chip, sortLabel))
                        Icon(
                            Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                },
                modifier = Modifier.testTag("gestures_sort_chip"),
            )
            ThemedDropdownMenu(
                expanded = sortMenuExpanded,
                onDismissRequest = { sortMenuExpanded = false },
            ) {
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(R.string.world_gestures_sort_az)) },
                    selected = sortOrder == GestureSortOrder.A_TO_Z,
                    onClick = {
                        onSortOrderChange(GestureSortOrder.A_TO_Z)
                        sortMenuExpanded = false
                    },
                    modifier = Modifier.testTag("gestures_sort_az"),
                )
                ThemedDropdownMenuItem(
                    text = { Text(stringResource(R.string.world_gestures_sort_active_first)) },
                    selected = sortOrder == GestureSortOrder.ACTIVE_FIRST,
                    onClick = {
                        onSortOrderChange(GestureSortOrder.ACTIVE_FIRST)
                        sortMenuExpanded = false
                    },
                    modifier = Modifier.testTag("gestures_sort_active_first"),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActiveGestureRow(
    gesture: ActiveGesture,
    selectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelection: () -> Unit,
    onLongPressSelect: () -> Unit,
    onPlay: () -> Unit,
    onEdit: (String) -> Unit,
    onDeactivate: () -> Unit,
) {
    val fallbackGestureName = stringResource(
        R.string.world_gestures_fallback_name,
        gesture.itemId.toString().take(8),
    )
    val gestureName = gesture.name.ifBlank { gesture.trigger.ifBlank { fallbackGestureName } }
    val triggerLabel = if (gesture.trigger.isNotBlank()) {
        stringResource(R.string.world_gestures_trigger_prefix, gesture.trigger)
    } else {
        ""
    }
    val stepsOrLoadingLabel = if (gesture.loaded) {
        pluralStringResource(R.plurals.world_gestures_steps_count, gesture.steps.size, gesture.steps.size)
    } else {
        stringResource(R.string.world_gestures_loading_asset)
    }
    val selectItemCd = stringResource(R.string.world_gestures_select_item_cd, gestureName)
    val hotkeyLabel = GestureEngine.formatHotkeyLabel(gesture.key, gesture.mask)
    val hotkeyBadgeCd = hotkeyLabel?.let { stringResource(R.string.world_gestures_hotkey_badge_cd, it) }

    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        shape = MaterialTheme.shapes.small,
        containerColor = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gesture_active_row_${gesture.itemId}")
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelection() },
                onLongClick = onLongPressSelect,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                ThemedCheckbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelection() },
                    modifier = Modifier
                        .semantics { contentDescription = selectItemCd }
                        .testTag("gesture_select_checkbox_${gesture.itemId}"),
                )
            }
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = gestureName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hotkeyLabel != null) {
                        ThemedSurface(
                            role = ThemedSurfaceRole.BADGE,
                            shape = MaterialTheme.shapes.extraSmall,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {
                                    if (hotkeyBadgeCd != null) {
                                        contentDescription = hotkeyBadgeCd
                                    }
                                }
                                .testTag("gesture_active_hotkey_${gesture.itemId}"),
                        ) {
                            Text(
                                text = hotkeyLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                val triggerInfo = buildString {
                    if (triggerLabel.isNotBlank()) append(triggerLabel)
                    if (gesture.replaceWith.isNotBlank()) {
                        if (isNotEmpty()) append(" ${LocaleFormatters.directionalArrow()} ")
                        append(gesture.replaceWith)
                    }
                    if (isNotEmpty()) append(" · ")
                    append(stepsOrLoadingLabel)
                }
                Text(
                    text = triggerInfo.ifBlank { "—" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedFilledTonalIconButton(
                onClick = onPlay,
                modifier = Modifier
                    .testTag("gesture_play_${gesture.itemId}")
                    .minimumInteractiveComponentSize(),
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.world_gestures_play_cd, gestureName),
                )
            }
            ThemedIconButton(
                onClick = { onEdit(gestureName) },
                modifier = Modifier
                    .testTag("gesture_edit_${gesture.itemId}")
                    .minimumInteractiveComponentSize(),
            ) {
                Icon(
                    Icons.Filled.Edit,
                    contentDescription = stringResource(R.string.world_gesture_editor_edit_item_cd, gestureName),
                )
            }
            if (!selectionMode) {
                ThemedIconButton(
                    onClick = onDeactivate,
                    modifier = Modifier
                        .testTag("gesture_deactivate_${gesture.itemId}")
                        .minimumInteractiveComponentSize(),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.world_gestures_deactivate_cd, gestureName),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InventoryGestureRow(
    item: InventoryItem,
    isActive: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelection: () -> Unit,
    onLongPressSelect: () -> Unit,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
    onActivate: () -> Unit,
    onDeactivate: () -> Unit,
) {
    val fallbackItemName = stringResource(
        R.string.world_gestures_fallback_name,
        item.id.toString().take(8),
    )
    val itemName = item.name.ifBlank { fallbackItemName }
    val activeLabel = stringResource(R.string.outfits_active_badge)
    val inactiveLabel = stringResource(R.string.world_gestures_inactive_gesture)
    val selectItemCd = stringResource(R.string.world_gestures_select_item_cd, itemName)

    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        shape = MaterialTheme.shapes.small,
        containerColor = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gesture_inv_row_${item.id}")
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelection() },
                onLongClick = onLongPressSelect,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                ThemedCheckbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelection() },
                    modifier = Modifier
                        .semantics { contentDescription = selectItemCd }
                        .testTag("gesture_inv_select_checkbox_${item.id}"),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    itemName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (isActive) activeLabel else item.description.ifBlank { inactiveLabel },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedIconButton(
                onClick = onPlay,
                modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.world_gestures_play_cd, itemName),
                )
            }
            ThemedIconButton(
                onClick = onEdit,
                modifier = Modifier
                    .testTag("gesture_inv_edit_${item.id}")
                    .minimumInteractiveComponentSize(),
            ) {
                Icon(
                    Icons.Filled.Edit,
                    contentDescription = stringResource(R.string.world_gesture_editor_edit_item_cd, itemName),
                )
            }
            if (!selectionMode) {
                ThemedIconButton(
                    onClick = if (isActive) onDeactivate else onActivate,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Icon(
                        Icons.Filled.PowerSettingsNew,
                        contentDescription = stringResource(
                            if (isActive) {
                                R.string.world_gestures_deactivate_cd
                            } else {
                                R.string.world_gestures_activate_cd
                            },
                            itemName,
                        ),
                        tint = if (isActive) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GesturesBulkActionBar(
    selectedCount: Int,
    hasVisibleItems: Boolean,
    allVisibleSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    onActivate: () -> Unit,
    onDeactivate: () -> Unit,
) {
    val densityTokens = LocalLinkpointLook.current.densityTokens
    ThemedSelectionActionBar(
        role = ThemedSurfaceRole.PANEL,
        shape = MaterialTheme.shapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentPadding = PaddingValues(
            horizontal = densityTokens.cardPadding,
            vertical = densityTokens.rowVerticalPadding,
        ),
        horizontalSpacing = densityTokens.listSpacing,
        verticalSpacing = densityTokens.listSpacing,
        modifier = Modifier.testTag("gestures_bulk_action_bar"),
        summary = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.world_gestures_bulk_selected_count,
                        selectedCount,
                        selectedCount,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("gestures_bulk_selected_count"),
                )
                ThemedButton(
                    enabled = hasVisibleItems,
                    onClick = onToggleSelectAll,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("gestures_bulk_select_all"),
                ) {
                    Text(
                        if (allVisibleSelected) {
                            stringResource(R.string.world_gestures_bulk_deselect_all)
                        } else {
                            stringResource(R.string.world_gestures_bulk_select_all)
                        },
                    )
                }
            }
        },
        actions = {
            ThemedButton(
                enabled = selectedCount > 0,
                onClick = onActivate,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("gestures_bulk_activate"),
            ) {
                Text(stringResource(R.string.world_gestures_bulk_activate))
            }
            ThemedButton(
                enabled = selectedCount > 0,
                onClick = onDeactivate,
                variant = ThemedButtonVariant.TONAL,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("gestures_bulk_deactivate"),
            ) {
                Text(stringResource(R.string.world_gestures_bulk_deactivate))
            }
        },
    )
}
