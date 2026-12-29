package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSitOverrideMode
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.AoSlotConfig
import app.linkpoint.core.tools.AoStepDirection
import app.linkpoint.core.tools.ZhaoAoImportResult
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.opaqueContainerColors
import app.linkpoint.viewer.ui.components.AsyncLoadState
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateContainer
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusText
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.resolveInventoryPickerLoadState
import app.linkpoint.viewer.ui.components.themedEnabledState
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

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
    var showRenameSetDialog by remember { mutableStateOf(false) }
    var showDeleteSetConfirm by remember { mutableStateOf(false) }
    var newSetName by remember { mutableStateOf("") }
    var renameSetName by remember { mutableStateOf("") }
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

    val liveSubtitle = resolveAoLiveSubtitle(runtime = runtime, activeSet = activeSet)

    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    var loadedAnimations by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedAnimations by remember { mutableStateOf(false) }
    LaunchedEffect(collapsed, showAnimPicker, inv.items, activeLocaleTags, defaultLocale) {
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
            locale = defaultLocale,
        )
        hasLoadedAnimations = true
    }

    var loadedNotecards by remember { mutableStateOf<List<InventoryItem>>(emptyList()) }
    var hasLoadedNotecards by remember { mutableStateOf(false) }
    LaunchedEffect(collapsed, showNotecardPicker, inv.items, activeLocaleTags, defaultLocale) {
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
            locale = defaultLocale,
        )
        hasLoadedNotecards = true
    }

    ThemedToolPanel(
        title = stringResource(R.string.world_ao_panel_title),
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
            AoTransportBar(
                enabled = profile.enabled,
                activeSet = activeSet,
                runtime = runtime,
                onStep = host::stepAoSlotNow,
            )

            ThemedSwitchRow(
                title = stringResource(R.string.world_ao_client_enabled_title),
                summary = stringResource(R.string.world_ao_client_enabled_summary),
                checked = profile.enabled,
                onCheckedChange = host::setAoEnabled,
                modifier = Modifier.testTag("ao_master_toggle"),
            )

            // AO Set selector + rename/delete controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedSectionTitle(
                    title = stringResource(R.string.world_ao_section_sets),
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ThemedIconButton(
                        onClick = {
                            renameSetName = activeSet.name
                            showRenameSetDialog = true
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("ao_rename_set_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.world_ao_rename_set_cd),
                        )
                    }
                    if (profile.sets.size > 1) {
                        ThemedIconButton(
                            onClick = { showDeleteSetConfirm = true },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("ao_delete_set_button"),
                        ) {
                            Icon(
                                Icons.Filled.DeleteOutline,
                                contentDescription = stringResource(R.string.world_ao_delete_active_set_cd),
                                tint = cs.error,
                            )
                        }
                    }
                }
            }
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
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
                    label = stringResource(R.string.world_ao_new_set_chip),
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
                        val notecardFolder = inv.personalSystemFolder(InventoryActionLogic.ASSET_NOTECARD)
                        if (notecardFolder != null && notecardFolder.id !in inv.loaded) {
                            loadNotecardFolder(notecardFolder.id)
                        }
                    },
                    modifier = Modifier.testTag("ao_import_notecard_button"),
                )
            }

            AoSitOverrideModeSelector(
                selectedMode = activeSet.sitOverrideMode,
                onSelectMode = { mode -> host.updateAoSetOptions(activeSet.id, sitOverrideMode = mode) },
            )

            ThemedSwitchRow(
                title = stringResource(R.string.world_ao_mouselook_stand_disable_title),
                summary = stringResource(R.string.world_ao_mouselook_stand_disable_summary),
                checked = activeSet.mouselookStandDisable,
                onCheckedChange = { host.updateAoSetOptions(activeSet.id, mouselookStandDisable = it) },
                modifier = Modifier.testTag("ao_mouselook_stand_disable_switch"),
            )

            ThemedSwitchRow(
                title = stringResource(R.string.world_ao_yield_hud_title),
                summary = stringResource(R.string.world_ao_yield_hud_summary),
                checked = activeSet.yieldToHudAo,
                onCheckedChange = { host.updateAoSetOptions(activeSet.id, yieldToHudAo = it) },
                modifier = Modifier.testTag("ao_yield_hud_switch"),
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Locomotion slot selector & assigned animations
            ThemedSectionTitle(stringResource(R.string.world_ao_section_animation_slots))
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (slot in AoSlot.entries) {
                    val count = activeSet.animationsFor(slot).size
                    val suffix = if (count > 0) " ($count)" else ""
                    ThemedChip(
                        selected = selectedSlot == slot,
                        onClick = { selectedSlot = slot },
                        label = { Text("${stringResource(slot.shortLabelRes())}$suffix") },
                        modifier = Modifier.testTag("ao_slot_${slot.name.lowercase()}"),
                    )
                }
            }

            AoSelectedSlotPane(
                activeSet = activeSet,
                selectedSlot = selectedSlot,
                runtime = runtime,
                onAddAnimation = {
                    animSearch = ""
                    animFolderState = AsyncLoadState.Idle
                    showAnimPicker = true
                    val animFolder = inv.personalSystemFolder(20)
                    if (animFolder != null && animFolder.id !in inv.loaded) {
                        loadAnimFolder(animFolder.id)
                    }
                },
                onUpdateSlotConfig = { cycleEnabled, randomize, cycleSeconds ->
                    host.updateAoSlotConfig(
                        setId = activeSet.id,
                        slot = selectedSlot,
                        cycleEnabled = cycleEnabled,
                        randomize = randomize,
                        cycleSeconds = cycleSeconds,
                    )
                },
                onPlayAnimation = { assetId -> host.selectAoSlotAnimation(selectedSlot, assetId) },
                onMoveAnimation = { from, to -> host.moveAoAnimation(selectedSlot, from, to) },
                onRemoveAnimation = { assetId -> host.removeAnimationFromAo(selectedSlot, assetId) },
            )
        }
    }

    if (showRenameSetDialog) {
        AoRenameSetDialog(
            name = renameSetName,
            onNameChange = { renameSetName = it },
            worldInput = host.worldInput,
            onSave = {
                host.renameAoSet(activeSet.id, renameSetName)
                showRenameSetDialog = false
            },
            onDismiss = { showRenameSetDialog = false },
        )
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
            title = stringResource(R.string.world_world_ao_add_animation, stringResource(selectedSlot.labelRes())),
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
                val animFolder = inv.personalSystemFolder(20)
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
                                    .audioClickable(role = Role.Button) {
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
            canDismiss = !importingNotecard,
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
                AoNotecardImportStatus(importingNotecard = importingNotecard, importError = importError)
                val notecardFolder = inv.personalSystemFolder(InventoryActionLogic.ASSET_NOTECARD)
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
                        val genericImportError = stringResource(R.string.world_ao_import_generic_error)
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
                                modifier = Modifier
                                    .themedEnabledState(!importingNotecard)
                                    .audioClickable(enabled = !importingNotecard, role = Role.Button) {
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
                                                        ?: genericImportError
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
            ) { Text(stringResource(R.string.world_world_ao_add_to, stringResource(chosenSlot.shortLabelRes()))) }
        },
        dismissButton = {
            ThemedButton(onClick = onDismiss, variant = ThemedButtonVariant.TEXT) {
                Text(stringResource(R.string.world_world_ao_cancel))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "\"${LocaleFormatters.isolateBidi(item.name)}\" ${LocaleFormatters.directionalArrow()} ${LocaleFormatters.isolateBidi(activeSet.name)}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.world_world_ao_choose_which_locomotion_slot_this),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ThemedFlowActionRow(
                horizontalSpacing = 6.dp,
            ) {
                for (slot in AoSlot.entries) {
                    ThemedChip(
                        selected = chosenSlot == slot,
                        onClick = { chosenSlot = slot },
                        label = { Text(stringResource(slot.shortLabelRes())) },
                        modifier = Modifier.testTag("add_to_ao_slot_${slot.name.lowercase()}"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun AoNotecardImportStatus(
    importingNotecard: Boolean,
    importError: String?,
) {
    val cs = MaterialTheme.colorScheme
    if (importingNotecard) {
        LinkpointLoadingState(
            layout = LinkpointLoadingLayout.Inline,
            size = 16.dp,
            label = stringResource(R.string.world_world_ao_importing_notecard),
            labelStyle = MaterialTheme.typography.bodySmall,
            labelColor = cs.primary,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.testTag("ao_notecard_importing"),
        )
    }
    importError?.let { err ->
        ThemedInlineStatusText(
            text = stringResource(R.string.world_world_ao_import_failed, err),
            style = MaterialTheme.typography.bodySmall,
            color = cs.error,
            liveRegionMode = LiveRegionMode.Assertive,
            modifier = Modifier.testTag("ao_notecard_import_error"),
        )
    }
}

@Composable
private fun resolveAoLiveSubtitle(
    runtime: app.linkpoint.core.tools.AoRuntimeState,
    activeSet: app.linkpoint.core.tools.AoSet,
): String {
    val hudAoFallback = stringResource(R.string.world_ao_hud_fallback)
    val activePlayingName = runtime.playingName
    return when {
        !runtime.enabled -> stringResource(
            R.string.world_ao_subtitle_off,
            activeSet.name,
            activeSet.totalAnimationCount(),
        )

        runtime.yieldedToHudAo -> {
            val src = runtime.hudAoConflictSourceName?.takeIf { it.isNotBlank() } ?: hudAoFallback
            stringResource(R.string.world_ao_subtitle_yielded, src)
        }

        runtime.mouselookSuppressed -> stringResource(R.string.world_ao_subtitle_mouselook_paused)

        runtime.yieldedToFurnitureSit -> resolveFurnitureYieldSubtitle(runtime.furnitureSitSourceName)

        runtime.hudAoConflictDetected && activePlayingName != null -> {
            val src = runtime.hudAoConflictSourceName?.takeIf { it.isNotBlank() } ?: hudAoFallback
            stringResource(
                R.string.world_ao_subtitle_hud_conflict,
                stringResource(runtime.detectedSlot.shortLabelRes()),
                activePlayingName,
                src,
            )
        }

        activePlayingName != null -> "${stringResource(runtime.detectedSlot.shortLabelRes())} · $activePlayingName"

        runtime.detectedSlot == AoSlot.SIT && activeSet.sitOverrideMode == AoSitOverrideMode.OFF ->
            stringResource(R.string.world_ao_subtitle_paused_furniture_sit)

        else -> "Active · ${stringResource(runtime.detectedSlot.shortLabelRes())} (no override assigned)"
    }
}

@Composable
private fun resolveFurnitureYieldSubtitle(sourceName: String?): String {
    val src = sourceName?.takeIf { it.isNotBlank() }
    return if (src != null) {
        stringResource(R.string.world_ao_subtitle_yielded_furniture_named, src)
    } else {
        stringResource(R.string.world_ao_subtitle_yielded_furniture)
    }
}

@Composable
private fun AoSitOverrideModeSelector(
    selectedMode: AoSitOverrideMode,
    onSelectMode: (AoSitOverrideMode) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ao_sit_override_selector"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.world_ao_override_furniture_title),
            style = MaterialTheme.typography.titleSmall,
            color = cs.onSurface,
        )
        Text(
            text = stringResource(selectedMode.summaryRes()),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        ThemedFlowActionRow(
            horizontalSpacing = 6.dp,
        ) {
            for (mode in AoSitOverrideMode.entries) {
                ThemedChip(
                    selected = selectedMode == mode,
                    onClick = { onSelectMode(mode) },
                    label = { Text(stringResource(mode.labelRes())) },
                    modifier = Modifier.testTag("ao_sit_override_mode_${mode.key}"),
                )
            }
        }
    }
}

@Composable
private fun AoTransportBar(
    enabled: Boolean,
    activeSet: AoSet,
    runtime: AoRuntimeState,
    onStep: (AoStepDirection) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activeSlot = runtime.detectedSlot
    val canStep = enabled && activeSet.animationsFor(activeSlot).size > 1
    val transportLabel = when {
        !enabled -> stringResource(R.string.world_ao_transport_off)

        runtime.mouselookSuppressed -> stringResource(R.string.world_ao_subtitle_mouselook_paused)

        runtime.yieldedToFurnitureSit -> resolveFurnitureYieldSubtitle(runtime.furnitureSitSourceName)

        runtime.playingName != null ->
            stringResource(
                R.string.world_ao_now_playing_format,
                stringResource(activeSlot.shortLabelRes()),
                runtime.playingName.orEmpty(),
            )

        else -> stringResource(R.string.world_ao_transport_idle_format, activeSet.name)
    }

    ThemedSurface(
        shape = MaterialTheme.shapes.medium,
        containerColor = cs.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ao_transport_bar"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.GraphicEq,
                contentDescription = null,
                tint = if (enabled && runtime.playingAssetId != null) cs.primary else cs.onSurfaceVariant,
            )
            Text(
                text = transportLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            ThemedIconButton(
                onClick = { onStep(AoStepDirection.PREVIOUS) },
                enabled = canStep,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("ao_prev_anim_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.SkipPrevious,
                    contentDescription = stringResource(R.string.world_ao_prev_anim_cd),
                )
            }
            ThemedIconButton(
                onClick = { onStep(AoStepDirection.NEXT) },
                enabled = canStep,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("ao_next_anim_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.SkipNext,
                    contentDescription = stringResource(R.string.world_ao_next_anim_cd),
                )
            }
        }
    }
}

@Composable
private fun AoSelectedSlotPane(
    activeSet: AoSet,
    selectedSlot: AoSlot,
    runtime: AoRuntimeState,
    onAddAnimation: () -> Unit,
    onUpdateSlotConfig: (cycleEnabled: Boolean?, randomize: Boolean?, cycleSeconds: Int?) -> Unit,
    onPlayAnimation: (UUID) -> Unit,
    onMoveAnimation: (fromIndex: Int, toIndex: Int) -> Unit,
    onRemoveAnimation: (UUID) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val slotAnims = activeSet.animationsFor(selectedSlot)
    val slotConfig = activeSet.slotConfigFor(selectedSlot)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${stringResource(selectedSlot.labelRes())} (${slotAnims.size})",
            style = MaterialTheme.typography.titleSmall,
            color = cs.onSurface,
        )
        ThemedHudChip(
            label = stringResource(R.string.world_ao_add_animation_chip),
            icon = Icons.Filled.Add,
            onClick = onAddAnimation,
            modifier = Modifier.testTag("ao_add_animation_button"),
        )
    }

    ThemedFlowActionRow(horizontalSpacing = 6.dp) {
        ThemedChip(
            selected = slotConfig.cycleEnabled,
            onClick = { onUpdateSlotConfig(!slotConfig.cycleEnabled, null, null) },
            label = { Text(stringResource(R.string.world_ao_cycle_chip)) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("ao_slot_cycle_toggle"),
        )
        ThemedChip(
            selected = slotConfig.randomize,
            onClick = { onUpdateSlotConfig(null, !slotConfig.randomize, null) },
            label = { Text(stringResource(R.string.world_ao_shuffle_chip)) },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("ao_slot_shuffle_toggle"),
        )
    }

    if (slotConfig.cycleEnabled) {
        ThemedLabeledSlider(
            label = stringResource(R.string.world_ao_cycle_interval_label),
            value = slotConfig.cycleSeconds.coerceIn(AoSlotConfig.MIN_CYCLE_SECONDS, 180).toFloat(),
            valueRange = AoSlotConfig.MIN_CYCLE_SECONDS.toFloat()..180f,
            steps = (180 - AoSlotConfig.MIN_CYCLE_SECONDS) / 5 - 1,
            onValueChange = { onUpdateSlotConfig(null, null, it.toInt()) },
            unit = SliderValueUnit.INTEGER,
            valueFormatter = { "${it.toInt()}s" },
            modifier = Modifier.testTag("ao_slot_cycle_slider"),
        )
    }

    if (slotAnims.isEmpty()) {
        Text(
            text = stringResource(
                R.string.world_world_ao_no_animation_assigned_yet_tap,
                stringResource(selectedSlot.labelRes()).lowercase(),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val playingColors = cs.opaqueContainerColors(ContainerTone.PRIMARY)
            slotAnims.forEachIndexed { index, anim ->
                val isPlaying = runtime.playingAssetId == anim.assetId
                ThemedSurface(
                    shape = MaterialTheme.shapes.small,
                    containerColor = if (isPlaying) playingColors.container else cs.surfaceContainerLow,
                    contentColor = if (isPlaying) playingColors.content else cs.onSurface,
                    useDefaultBorder = isPlaying,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ao_anim_row_${anim.assetId}"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .audioClickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.world_ao_play_anim_cd, anim.name),
                            ) { onPlayAnimation(anim.assetId) }
                            .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
                            .testTag("ao_play_anim_${anim.assetId}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.PlayCircle else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = if (isPlaying) playingColors.content else cs.onSurfaceVariant,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = anim.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isPlaying) {
                                Text(
                                    text = stringResource(R.string.world_world_ao_playing_now),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = playingColors.content,
                                )
                            }
                        }
                        if (slotAnims.size > 1) {
                            ThemedIconButton(
                                onClick = { onMoveAnimation(index, index - 1) },
                                enabled = index > 0,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("ao_move_up_anim_${anim.assetId}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.KeyboardArrowUp,
                                    contentDescription = stringResource(R.string.world_ao_move_up_cd, anim.name),
                                )
                            }
                            ThemedIconButton(
                                onClick = { onMoveAnimation(index, index + 1) },
                                enabled = index < slotAnims.lastIndex,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("ao_move_down_anim_${anim.assetId}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.KeyboardArrowDown,
                                    contentDescription = stringResource(R.string.world_ao_move_down_cd, anim.name),
                                )
                            }
                        }
                        ThemedIconButton(
                            onClick = { onRemoveAnimation(anim.assetId) },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("ao_remove_anim_${anim.assetId}"),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(
                                    R.string.world_ao_remove_from_slot_cd,
                                    anim.name,
                                    stringResource(selectedSlot.labelRes()),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AoRenameSetDialog(
    name: String,
    onNameChange: (String) -> Unit,
    worldInput: WorldInputController,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    ThemedDialog(
        title = stringResource(R.string.world_ao_rename_set_title),
        onDismissRequest = onDismiss,
        confirmButton = {
            ThemedButton(
                onClick = onSave,
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier.testTag("ao_rename_set_confirm"),
            ) { Text(stringResource(R.string.world_ao_rename_set_save)) }
        },
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
            ) { Text(stringResource(R.string.world_world_ao_cancel)) }
        },
    ) {
        ThemedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text(stringResource(R.string.world_world_ao_set_name)) },
            placeholder = { Text(stringResource(R.string.world_world_ao_e_g_formal_club_casual)) },
            singleLine = true,
            modifier =
            Modifier
                .fillMaxWidth()
                .worldTextInputFocus(worldInput)
                .testTag("ao_rename_set_name_input"),
        )
    }
}
