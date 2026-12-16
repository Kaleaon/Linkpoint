package app.linkpoint.viewer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.ZhaoAoImportResult
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AsyncLoadState
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateContainer
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.resolveInventoryPickerLoadState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * In-world **Client-Side Animation Overrider (AO)** manager sheet docked directly in the World HUD.
 * Drives `AgentAnimation` natively without script lag or HUD attachment slots, and follows all
 * Linkpoint themes and layout packs via [ThemedToolPanel] and Material 3 color tokens.
 */
@Composable
fun WorldAoDrawer(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val profile by host.aoProfile.collectAsState()
    val runtime by host.aoRuntime.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    val scope = rememberCoroutineScope()

    val activeSet = profile.activeSet()
    var selectedSlot by remember { mutableStateOf(AoSlot.STAND) }
    var showCreateSetDialog by remember { mutableStateOf(false) }
    var showDeleteSetConfirm by remember { mutableStateOf(false) }
    var newSetName by remember { mutableStateOf("") }
    var showAnimPicker by remember { mutableStateOf(false) }
    var animSearch by remember { mutableStateOf("") }
    var animFolderState by remember { mutableStateOf<AsyncLoadState<Unit>>(AsyncLoadState.Idle) }
    var showNotecardPicker by remember { mutableStateOf(false) }
    var notecardSearch by remember { mutableStateOf("") }
    var notecardFolderState by remember { mutableStateOf<AsyncLoadState<Unit>>(AsyncLoadState.Idle) }
    var importingNotecard by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var importResult by remember { mutableStateOf<ZhaoAoImportResult?>(null) }

    val loadingAnimsMsg = stringResource(R.string.world_world_ao_loading_animations_folder)
    val loadAnimsFailedMsg = stringResource(R.string.world_ao_load_animations_failed)
    val loadingNotecardsMsg = stringResource(R.string.world_world_ao_loading_notecards_folder)
    val loadNotecardsFailedMsg = stringResource(R.string.world_ao_load_notecards_failed)

    fun loadAnimFolder(folderId: java.util.UUID) {
        scope.launch {
            animFolderState = AsyncLoadState.Loading(loadingAnimsMsg)
            try {
                host.session.fetchInventoryFolder(folderId)
                animFolderState = AsyncLoadState.Loaded(Unit)
            } catch (e: CancellationException) {
                animFolderState = AsyncLoadState.Idle
                throw e
            } catch (_: Exception) {
                animFolderState = AsyncLoadState.Error(loadAnimsFailedMsg)
            }
        }
    }

    fun loadNotecardFolder(folderId: java.util.UUID) {
        scope.launch {
            notecardFolderState = AsyncLoadState.Loading(loadingNotecardsMsg)
            try {
                host.session.fetchInventoryFolder(folderId)
                notecardFolderState = AsyncLoadState.Loaded(Unit)
            } catch (e: CancellationException) {
                notecardFolderState = AsyncLoadState.Idle
                throw e
            } catch (_: Exception) {
                notecardFolderState = AsyncLoadState.Error(loadNotecardsFailedMsg)
            }
        }
    }

    val liveSubtitle =
        when {
            !runtime.enabled -> "Off · ${activeSet.name} (${activeSet.totalAnimationCount()} anims)"

            runtime.yieldedToHudAo -> {
                val src = runtime.hudAoConflictSourceName?.takeIf { it.isNotBlank() } ?: "HUD AO"
                "Yielded to $src"
            }

            runtime.hudAoConflictDetected && runtime.playingName != null -> {
                val src = runtime.hudAoConflictSourceName?.takeIf { it.isNotBlank() } ?: "HUD AO"
                "${runtime.detectedSlot.shortLabel} · ${runtime.playingName} · HUD conflict ($src)"
            }

            runtime.playingName != null -> "${runtime.detectedSlot.shortLabel} · ${runtime.playingName}"

            runtime.detectedSlot == AoSlot.SIT && !activeSet.overrideSits -> "Paused on furniture sit"

            else -> "Active · ${runtime.detectedSlot.shortLabel} (no override assigned)"
        }

    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    var loadedAnimations by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedAnimations by remember { mutableStateOf(false) }
    LaunchedEffect(collapsed, showAnimPicker, inv.items) {
        if (collapsed || !showAnimPicker) {
            hasLoadedAnimations = false
            return@LaunchedEffect
        }
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = false,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedAnimations,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        loadedAnimations = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
            items = inv.items,
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            dispatcher = Dispatchers.Default,
        )
        hasLoadedAnimations = true
    }

    var loadedNotecards by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedNotecards by remember { mutableStateOf(false) }
    LaunchedEffect(collapsed, showNotecardPicker, inv.items) {
        if (collapsed || !showNotecardPicker) {
            hasLoadedNotecards = false
            return@LaunchedEffect
        }
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = false,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedNotecards,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        loadedNotecards = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
            items = inv.items,
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            dispatcher = Dispatchers.Default,
        )
        hasLoadedNotecards = true
    }

    ThemedToolPanel(
        title = "Animation Overrider",
        subtitle = liveSubtitle,
        accentColor = cs.primary,
        onClose = onClose,
        showBody = !collapsed,
        headerActions = {
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = toggleCollapsed,
                testTag = "ao_collapse_toggle",
            )
        },
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("world_ao_drawer"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemedSwitchRow(
                title = "Client-Side AO Enabled",
                summary = "Overrides Stand, Walk, Run, Fly, Hover, and Sit without scripted HUDs",
                checked = profile.enabled,
                onCheckedChange = host::setAoEnabled,
                modifier = Modifier.testTag("ao_master_toggle"),
            )

            // AO Set selector + create/delete controls
            ThemedSectionTitle("AO Sets")
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (set in profile.sets) {
                    ThemedChip(
                        selected = set.id == activeSet.id,
                        onClick = { host.selectAoSet(set.id) },
                        label = { Text("${set.name} (${set.totalAnimationCount()})") },
                        modifier = Modifier.testTag("ao_set_chip_${set.id}"),
                    )
                }
                ThemedHudChip(
                    label = "New Set",
                    icon = Icons.Filled.Add,
                    onClick = {
                        newSetName = ""
                        showCreateSetDialog = true
                    },
                    modifier = Modifier.testTag("ao_new_set_button"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.world_world_ao_import_notecard),
                    icon = Icons.Filled.Description,
                    onClick = {
                        notecardSearch = ""
                        importError = null
                        notecardFolderState = AsyncLoadState.Idle
                        showNotecardPicker = true
                        val notecardFolder =
                            inv.folders.values.firstOrNull {
                                it.typeDefault == InventoryActionLogic.ASSET_NOTECARD
                            }
                        if (notecardFolder != null && notecardFolder.id !in inv.loaded) {
                            loadNotecardFolder(notecardFolder.id)
                        }
                    },
                    modifier = Modifier.testTag("ao_import_notecard_button"),
                )
                if (profile.sets.size > 1) {
                    ThemedIconButton(
                        onClick = { showDeleteSetConfirm = true },
                        modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("ao_delete_set_button"),
                    ) {
                        Icon(
                            Icons.Filled.DeleteOutline,
                            contentDescription = "Delete active AO set",
                            tint = cs.error,
                        )
                    }
                }
            }

            // Stand cycling & sit-override controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedHudChip(
                    label = "Next Stand",
                    icon = Icons.Filled.SkipNext,
                    enabled = profile.enabled && activeSet.animationsFor(AoSlot.STAND).size > 1,
                    onClick = host::cycleAoStandNow,
                    modifier = Modifier.testTag("ao_next_stand_button"),
                )
                ThemedHudChip(
                    label = if (activeSet.randomizeStands) "Shuffle: On" else "Shuffle: Off",
                    checked = activeSet.randomizeStands,
                    onClick = {
                        host.updateAoSetOptions(activeSet.id, randomizeStands = !activeSet.randomizeStands)
                    },
                    modifier = Modifier.testTag("ao_shuffle_chip"),
                )
            }

            ThemedLabeledSlider(
                label = "Stand Cycle Interval",
                value = activeSet.standCycleSeconds.toFloat(),
                onValueChange = { secs ->
                    host.updateAoSetOptions(activeSet.id, standCycleSeconds = secs.toInt())
                },
                valueRange = 5f..180f,
                unit = SliderValueUnit.INTEGER,
                valueFormatter = { "${it.toInt()}s" },
                sliderModifier = Modifier.testTag("ao_stand_cycle_slider"),
            )

            ThemedSwitchRow(
                title = "Override Furniture Sits",
                summary = "Off yields cleanly to chairs and poseballs when seated",
                checked = activeSet.overrideSits,
                onCheckedChange = { host.updateAoSetOptions(activeSet.id, overrideSits = it) },
                modifier = Modifier.testTag("ao_override_sits_switch"),
            )

            ThemedSwitchRow(
                title = "Yield to Worn HUD AO",
                summary = "Pauses client AO when a worn scripted HUD animates your avatar",
                checked = activeSet.yieldToHudAo,
                onCheckedChange = { host.updateAoSetOptions(activeSet.id, yieldToHudAo = it) },
                modifier = Modifier.testTag("ao_yield_hud_switch"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Locomotion slot selector & assigned animations
            ThemedSectionTitle("Animation Slots")
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (slot in AoSlot.entries) {
                    val count = activeSet.animationsFor(slot).size
                    val suffix = if (count > 0) " ($count)" else ""
                    ThemedChip(
                        selected = selectedSlot == slot,
                        onClick = { selectedSlot = slot },
                        label = { Text("${slot.shortLabel}$suffix") },
                        modifier = Modifier.testTag("ao_slot_${slot.name.lowercase()}"),
                    )
                }
            }

            val assigned = activeSet.animationsFor(selectedSlot)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${selectedSlot.label} (${assigned.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                )
                ThemedHudChip(
                    label = "Add Animation",
                    icon = Icons.Filled.Add,
                    active = true,
                    onClick = {
                        animSearch = ""
                        animFolderState = AsyncLoadState.Idle
                        showAnimPicker = true
                        val animFolder = inv.folders.values.firstOrNull { it.typeDefault == 20 }
                        if (animFolder != null && animFolder.id !in inv.loaded) {
                            loadAnimFolder(animFolder.id)
                        }
                    },
                    modifier = Modifier.testTag("ao_add_anim_button"),
                )
            }

            if (assigned.isEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerHigh.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text =
                        stringResource(
                            R.string.world_world_ao_no_animation_assigned_yet_tap,
                            selectedSlot.label.lowercase(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (entry in assigned) {
                        val isPlaying = runtime.enabled && runtime.playingAssetId == entry.assetId
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color =
                            if (isPlaying) {
                                cs.primaryContainer.copy(
                                    alpha = 0.72f,
                                )
                            } else {
                                cs.surfaceContainerHigh.copy(alpha = 0.65f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.DirectionsRun,
                                    contentDescription = null,
                                    tint = if (isPlaying) cs.primary else cs.onSurfaceVariant,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isPlaying) {
                                        Text(
                                            text = stringResource(R.string.world_world_ao_playing_now),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.primary,
                                        )
                                    }
                                }
                                ThemedIconButton(
                                    onClick = { host.removeAnimationFromAo(selectedSlot, entry.assetId) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("ao_remove_anim_${entry.assetId}"),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "Remove ${entry.name} from ${selectedSlot.label}",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteSetConfirm && profile.sets.size > 1) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_ao_confirm_delete_set_title),
            message = stringResource(R.string.world_ao_confirm_delete_set_message, activeSet.name),
            confirmLabel = stringResource(R.string.world_confirm_delete_action),
            onConfirm = {
                showDeleteSetConfirm = false
                host.deleteAoSet(activeSet.id)
            },
            onDismiss = { showDeleteSetConfirm = false },
            confirmTestTag = "ao_delete_set_confirm",
        )
    }

    if (showCreateSetDialog) {
        ThemedDialog(
            title = stringResource(R.string.world_world_ao_new_ao_set),
            onDismissRequest = { showCreateSetDialog = false },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        host.createAoSet(newSetName)
                        showCreateSetDialog = false
                    },
                    enabled = newSetName.trim().isNotEmpty(),
                ) { Text(stringResource(R.string.world_world_ao_create)) }
            },
            dismissButton = {
                ThemedButton(onClick = {
                    showCreateSetDialog = false
                }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.world_world_ao_cancel)) }
            },
        ) {
            ThemedTextField(
                value = newSetName,
                onValueChange = { newSetName = it },
                label = { Text(stringResource(R.string.world_world_ao_set_name)) },
                placeholder = { Text(stringResource(R.string.world_world_ao_e_g_formal_club_casual)) },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("ao_new_set_name_input"),
            )
        }
    }

    if (showAnimPicker) {
        val filtered =
            remember(loadedAnimations, animSearch) {
                val q = animSearch.trim().lowercase()
                if (q.isEmpty()) {
                    loadedAnimations
                } else {
                    loadedAnimations.filter { it.name.lowercase().contains(q) }
                }
            }
        ThemedDialog(
            title = stringResource(R.string.world_world_ao_add_animation, selectedSlot.label),
            onDismissRequest = { showAnimPicker = false },
            modifier = Modifier.testTag("ao_anim_picker_dialog"),
            scrollableBody = false,
            confirmButton = {
                ThemedButton(onClick = {
                    showAnimPicker = false
                }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.world_world_ao_done)) }
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = animSearch,
                    onValueChange = { animSearch = it },
                    label = { Text(stringResource(R.string.world_world_ao_filter_animations)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("ao_anim_picker_search"),
                )
                val animFolder = inv.folders.values.firstOrNull { it.typeDefault == 20 }
                val animPickerState = resolveInventoryPickerLoadState(animFolderState, filtered)
                LinkpointAsyncStateContainer(
                    state = animPickerState,
                    modifier = Modifier.fillMaxWidth(),
                    loadingLabel = loadingAnimsMsg,
                    loadingLayout = LinkpointLoadingLayout.Inline,
                    emptyMessage = stringResource(R.string.world_world_ao_no_loaded_animations_found_browse),
                    emptyAction = if (animFolder != null) {
                        {
                            ThemedButton(
                                onClick = { loadAnimFolder(animFolder.id) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.world_world_ao_load_animations_folder))
                            }
                        }
                    } else {
                        null
                    },
                    errorMessage = loadAnimsFailedMsg,
                    onRetry = animFolder?.let { folder -> { loadAnimFolder(folder.id) } },
                    testTagPrefix = "ao_anim_picker",
                ) { animItems ->
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        for (item in animItems.take(80)) {
                            SafeListItem(
                                headlineContent = {
                                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent =
                                item.description.takeIf { it.isNotBlank() }?.let { desc ->
                                    { Text(desc, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier =
                                Modifier
                                    .clickable(role = Role.Button) {
                                        host.addAnimationToAo(selectedSlot, item)
                                        showAnimPicker = false
                                    },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNotecardPicker) {
        val filteredNotecards =
            remember(loadedNotecards, notecardSearch) {
                val q = notecardSearch.trim().lowercase()
                if (q.isEmpty()) {
                    loadedNotecards
                } else {
                    loadedNotecards.filter { it.name.lowercase().contains(q) }
                }
            }
        ThemedDialog(
            title = stringResource(R.string.world_world_ao_import_zhao_title),
            onDismissRequest = {
                if (!importingNotecard) {
                    showNotecardPicker = false
                }
            },
            modifier = Modifier.testTag("ao_notecard_picker_dialog"),
            scrollableBody = false,
            confirmButton = {
                ThemedButton(
                    onClick = { showNotecardPicker = false },
                    enabled = !importingNotecard,
                    variant = ThemedButtonVariant.TEXT,
                ) { Text(stringResource(R.string.world_world_ao_cancel)) }
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = notecardSearch,
                    onValueChange = { notecardSearch = it },
                    label = { Text(stringResource(R.string.world_world_ao_filter_notecards)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("ao_notecard_picker_search"),
                )
                if (importingNotecard) {
                    Text(
                        text = stringResource(R.string.world_world_ao_importing_notecard),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.primary,
                    )
                }
                importError?.let { err ->
                    Text(
                        text = stringResource(R.string.world_world_ao_import_failed, err),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                    )
                }
                val notecardFolder =
                    inv.folders.values.firstOrNull {
                        it.typeDefault == InventoryActionLogic.ASSET_NOTECARD
                    }
                val notecardPickerState = resolveInventoryPickerLoadState(notecardFolderState, filteredNotecards)
                LinkpointAsyncStateContainer(
                    state = notecardPickerState,
                    modifier = Modifier.fillMaxWidth(),
                    loadingLabel = loadingNotecardsMsg,
                    loadingLayout = LinkpointLoadingLayout.Inline,
                    emptyMessage = stringResource(R.string.world_world_ao_no_loaded_notecards_found),
                    emptyAction = if (notecardFolder != null) {
                        {
                            ThemedButton(
                                onClick = { loadNotecardFolder(notecardFolder.id) },
                                enabled = !importingNotecard,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.world_world_ao_load_notecards_folder))
                            }
                        }
                    } else {
                        null
                    },
                    errorMessage = loadNotecardsFailedMsg,
                    onRetry = notecardFolder?.let { folder -> { loadNotecardFolder(folder.id) } },
                    testTagPrefix = "ao_notecard_picker",
                ) { notecardItems ->
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        for (item in notecardItems.take(80)) {
                            val folderName = inv.folders[item.parentId]?.name?.takeIf { it.isNotBlank() }
                            SafeListItem(
                                headlineContent = {
                                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent =
                                folderName?.let { folder ->
                                    { Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier =
                                Modifier
                                    .clickable(enabled = !importingNotecard, role = Role.Button) {
                                        scope.launch {
                                            importingNotecard = true
                                            importError = null
                                            try {
                                                val res = host.importZhaoAoNotecard(item)
                                                showNotecardPicker = false
                                                importResult = res
                                            } catch (e: kotlinx.coroutines.CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                importError =
                                                    e.message?.takeIf { it.isNotBlank() }
                                                        ?: e::class.simpleName
                                                        ?: "error"
                                            } finally {
                                                importingNotecard = false
                                            }
                                        }
                                    },
                            )
                        }
                    }
                }
            }
        }
    }

    importResult?.let { result ->
        ThemedDialog(
            title = stringResource(R.string.world_world_ao_import_result_title),
            onDismissRequest = { importResult = null },
            modifier = Modifier.testTag("ao_import_result_dialog"),
            scrollableBody = false,
            confirmButton = {
                ThemedButton(
                    onClick = { importResult = null },
                    modifier = Modifier.testTag("ao_import_result_done"),
                ) { Text(stringResource(R.string.world_world_ao_done)) }
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (result.importedCount > 0) {
                    val animCountLabel =
                        pluralStringResource(
                            R.plurals.world_world_ao_animation_count,
                            result.importedCount,
                            result.importedCount,
                        )
                    val slotCountLabel =
                        pluralStringResource(
                            R.plurals.world_world_ao_slot_count,
                            result.populatedSlotCount,
                            result.populatedSlotCount,
                        )
                    Text(
                        text =
                        stringResource(
                            R.string.world_world_ao_import_summary,
                            animCountLabel,
                            slotCountLabel,
                            result.setName,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.world_world_ao_import_none_matched, result.setName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.error,
                    )
                }
                if (result.missingAnimations.isNotEmpty()) {
                    Text(
                        text =
                        stringResource(
                            R.string.world_world_ao_import_missing_heading,
                            result.missingAnimations.size,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = cs.onSurface,
                    )
                    Column(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (missingName in result.missingAnimations) {
                            Text(
                                text = "• $missingName",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.world_world_ao_import_missing_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Reusable themed dialog invoked from the Inventory tab to assign an Animation item directly to
 * any slot in the active client-side AO set.
 */
@Composable
fun AddAnimationToAoDialog(
    host: ViewerHost,
    item: InventoryItem,
    onDismiss: () -> Unit,
) {
    val profile by host.aoProfile.collectAsState()
    val activeSet = profile.activeSet()
    var chosenSlot by remember { mutableStateOf(AoSlot.STAND) }

    ThemedDialog(
        title = stringResource(R.string.world_world_ao_add_to_client_side_ao),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("inventory_add_to_ao_dialog"),
        confirmButton = {
            ThemedButton(
                onClick = {
                    host.addAnimationToAo(chosenSlot, item)
                    if (!profile.enabled) host.setAoEnabled(true)
                    onDismiss()
                },
                modifier = Modifier.testTag("add_to_ao_confirm"),
            ) { Text(stringResource(R.string.world_world_ao_add_to, chosenSlot.shortLabel)) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) {
                Text(stringResource(R.string.world_world_ao_cancel))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "\"${item.name}\" → ${activeSet.name}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.world_world_ao_choose_which_locomotion_slot_this),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (slot in AoSlot.entries) {
                    ThemedChip(
                        selected = chosenSlot == slot,
                        onClick = { chosenSlot = slot },
                        label = { Text(slot.shortLabel) },
                        modifier = Modifier.testTag("add_to_ao_slot_${slot.name.lowercase()}"),
                    )
                }
            }
        }
    }
}
