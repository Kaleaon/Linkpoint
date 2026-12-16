package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewInAr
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.SliderNumericInputConfig
import app.linkpoint.viewer.ui.components.SliderNumericInputMode
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedUndoRedoHeaderActions
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.launch
/** True when Body Shape Studio's Sync to Grid action should be enabled. */
internal fun canSyncBodyShapeToGrid(
    hydrated: Boolean,
    isConnected: Boolean,
    syncState: AppearanceSyncState,
): Boolean = hydrated && isConnected && !syncState.isActive

/**
 * Shared reactive Body Shape editor content used both inside [OutfitsAppearanceScreen] and inside
 * the dockable [BodyShapeStudioSheet] half-sheet over [WorldScreen].
 */
@Composable
internal fun BodyShapeStudioContent(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    compactHeader: Boolean = false,
    onOpenLivePreview: (() -> Unit)? = null,
) {
    val selfId = host.session.selfId
    val ctx = LocalContext.current
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    val scope = rememberCoroutineScope()
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val connState by host.session.state.collectAsState()
    val syncState by host.session.appearanceSyncState.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val isSyncInProgress = syncState.isActive
    val editorState by host.appearanceDraft.state.collectAsState()
    val canUndoShape by host.appearanceDraft.canUndo.collectAsState()
    val canRedoShape by host.appearanceDraft.canRedo.collectAsState()
    val categories = remember { VisualParams.SHAPE_CATEGORIES }
    var selectedCategory by rememberSaveable { mutableStateOf(categories.firstOrNull() ?: "Body") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var localStatus by remember { mutableStateOf<String?>(null) }
    var syncError by remember { mutableStateOf<String?>(null) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme

    val wornShapeItem = remember(inv, wornWearables) { host.session.wornShapeInventoryItem(inv) }
    val wornShapeItemId = wornWearables[WearableType.SHAPE]?.lastOrNull()?.itemId ?: wornShapeItem?.id
    val defaultNewShapeName = remember(wornShapeItem, wornWearables) {
        val base = wornShapeItem?.name?.takeIf { it.isNotBlank() }
            ?: wornWearables[WearableType.SHAPE]?.firstOrNull()?.name?.takeIf { it.isNotBlank() }
            ?: "My Shape"
        "$base (Edited)".take(63)
    }

    val revertedMessage = stringResource(R.string.settings_outfits_appearance_reverted_shape)
    val restoredMessage = stringResource(R.string.settings_outfits_restored_shape_edits)
    val resetMessage = stringResource(R.string.settings_outfits_appearance_reset_local_shape)
    val disconnectedMessage = stringResource(R.string.settings_outfits_appearance_shape_disconnected)
    val undidMessage = stringResource(R.string.settings_outfits_appearance_undid_edit)
    val redidMessage = stringResource(R.string.settings_outfits_appearance_redid_edit)
    val comparingBaselineMessage = stringResource(R.string.settings_outfits_appearance_comparing_baseline)
    val showingCurrentEditsMessage = stringResource(R.string.settings_outfits_appearance_showing_current_edits)

    LaunchedEffect(selfId) {
        host.appearanceDraft.bindSelfId(selfId, host.session.scene.avatarAppearance(selfId))
    }

    LaunchedEffect(selfId, appearanceRevision) {
        val latest = host.session.scene.avatarAppearance(selfId)
        host.appearanceDraft.onAppearanceUpdate(selfId, latest)
    }

    LaunchedEffect(syncState) {
        val currentShapeItemId = host.session.wornWearables.value[WearableType.SHAPE]?.lastOrNull()?.itemId
            ?: wornShapeItemId
        host.appearanceDraft.onSyncStateChanged(syncState, shapeItemId = currentShapeItemId)
    }

    fun applyParamsToScene(next: ByteArray) {
        applyShapePreviewToScene(host, selfId, next)
    }

    fun handleUndo() {
        val nextState = host.appearanceDraft.onUndo()
        applyParamsToScene(nextState.previewParams)
        syncError = null
        localStatus = undidMessage
    }

    fun handleRedo() {
        val nextState = host.appearanceDraft.onRedo()
        applyParamsToScene(nextState.previewParams)
        syncError = null
        localStatus = redidMessage
    }

    fun handleToggleCompare() {
        val nextState = host.appearanceDraft.onToggleCompareBaseline()
        applyParamsToScene(nextState.previewParams)
        localStatus = if (nextState.comparingBaseline) comparingBaselineMessage else showingCurrentEditsMessage
    }

    fun handleRevert() {
        val previousState = host.appearanceDraft.state.value.snapshot()
        val nextState = host.appearanceDraft.onRevert()
        applyParamsToScene(nextState.previewParams)
        syncError = null
        localStatus = revertedMessage
        val msg = ctx.getString(R.string.settings_outfits_revert_shape_undo)
        val undoLabel = ctx.getString(R.string.shell_undo_action)
        scope.launch {
            val _ = showUndoSnackbar(snack, msg, undoLabel) {
                host.appearanceDraft.restoreStateSnapshot(previousState)
                applyParamsToScene(previousState.params)
                localStatus = restoredMessage
            }
        }
    }

    fun handleResetNeutral() {
        val current = host.appearanceDraft.state.value
        val shapeItemId = wornShapeItem?.id ?: wornWearables[WearableType.SHAPE]?.lastOrNull()?.itemId
        val previousWearable = current.activeWearableFor(WearableType.SHAPE, shapeItemId)
            ?: current.activeWearableFor(WearableType.SHAPE)
        val previousParams = current.params.copyOf()
        val wasSlotDirty = current.hasDirtyLayerInSlot(WearableType.SHAPE)
        val nextState = host.appearanceDraft.onResetNeutral(itemId = shapeItemId)
        applyParamsToScene(nextState.previewParams)
        syncError = null
        localStatus = resetMessage
        val msg = ctx.getString(R.string.settings_outfits_reset_shape_undo)
        val undoLabel = ctx.getString(R.string.shell_undo_action)
        scope.launch {
            val _ = showUndoSnackbar(snack, msg, undoLabel) {
                val restored = host.appearanceDraft.restoreSlotSnapshot(
                    slot = WearableType.SHAPE,
                    previousWearable = previousWearable,
                    previousParams = previousParams,
                    wasSlotDirty = wasSlotDirty,
                    itemId = shapeItemId,
                )
                applyParamsToScene(restored.params)
                localStatus = revertedMessage
            }
        }
    }

    fun launchShapeSync(
        saveAsNew: Boolean = false,
        newShapeName: String? = null,
    ) {
        val currentState = host.appearanceDraft.state.value
        if (!canSyncBodyShapeToGrid(currentState.hydrated, isConnected, syncState)) return
        localStatus = null
        syncError = null
        host.appearanceDraft.onSyncStarted()
        host.session.clearAppearanceSyncStatus()
        scope.launch {
            var syncedOk = false
            val err = executeShapeSyncAction(
                isConnected = isConnected,
                disconnectedError = disconnectedMessage,
            ) {
                syncedOk =
                    host.session.saveAndSyncShape(
                        visualParams = padVisualParams(host.appearanceDraft.state.value.params),
                        saveAsNew = saveAsNew,
                        newShapeName = newShapeName,
                    )
                syncedOk
            }
            if (err != null) {
                syncError = err
                host.appearanceDraft.onSyncFinishedWithError()
            } else if (!syncedOk) {
                val failedMessage = (host.session.appearanceSyncState.value as? AppearanceSyncState.Failed)?.message
                syncError = failedMessage?.takeIf { it.isNotBlank() } ?: "Could not save body shape."
                host.appearanceDraft.onSyncFinishedWithError()
            }
        }
    }

    fun handleSyncToGrid() {
        launchShapeSync(saveAsNew = false)
    }

    val isMale = editorState.isMale
    val allGrouped = remember(isMale) {
        BodyShapeEditorLogic.groupedSlidersForSlot(WearableType.SHAPE, isMale)
    }
    val sexFilteredCount = remember(allGrouped) { allGrouped.values.sumOf { it.size } }
    val trimmedQuery = searchQuery.trim()
    val grouped = remember(trimmedQuery, selectedCategory, isMale) {
        BodyShapeEditorLogic.visibleGroupedSliders(
            slot = WearableType.SHAPE,
            selectedCategory = selectedCategory,
            query = trimmedQuery,
            isMale = isMale,
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("shape_studio_list"),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = if (compactHeader) 8.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "shape_header") {
                if (compactHeader) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_outfits_appearance_live_shape_morphs),
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface,
                        )
                        BodyShapeHistoryBar(
                            editorState = editorState,
                            isSyncInProgress = isSyncInProgress,
                            onUndo = ::handleUndo,
                            onRedo = ::handleRedo,
                            onToggleCompare = ::handleToggleCompare,
                        )
                        BodyShapeActionRow(
                            editorState = editorState,
                            isConnected = isConnected,
                            isSyncInProgress = isSyncInProgress,
                            onRevert = ::handleRevert,
                            onResetNeutral = ::handleResetNeutral,
                            onSyncToGrid = ::handleSyncToGrid,
                        )
                        BodyShapeStatusBanner(
                            hydrated = editorState.hydrated,
                            isConnected = isConnected,
                            syncState = syncState,
                            localStatus = localStatus,
                            syncError = syncError,
                            onRetrySync = ::handleSyncToGrid,
                            onSaveAsNew = { showSaveAsDialog = true },
                        )
                    }
                } else {
                    ThemedToolPanel(
                        title = stringResource(R.string.settings_outfits_appearance_live_shape_morphs),
                        subtitle = stringResource(R.string.settings_outfits_appearance_live_shape_subtitle),
                        headerActions = {
                            ThemedUndoRedoHeaderActions(
                                canUndo = canUndoShape && !isSyncInProgress,
                                canRedo = canRedoShape && !isSyncInProgress,
                                onUndo = ::handleUndo,
                                onRedo = ::handleRedo,
                                undoTestTag = "shape_undo_button",
                                redoTestTag = "shape_redo_button",
                            )
                            if (onOpenLivePreview != null) {
                                ThemedHudChip(
                                    label = stringResource(R.string.settings_outfits_appearance_live_3d_preview),
                                    icon = Icons.Filled.ViewInAr,
                                    active = true,
                                    onClick = onOpenLivePreview,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("shape_open_live_preview"),
                                )
                            }
                        },
                    ) {
                        BodyShapeHistoryBar(
                            editorState = editorState,
                            isSyncInProgress = isSyncInProgress,
                            onUndo = ::handleUndo,
                            onRedo = ::handleRedo,
                            onToggleCompare = ::handleToggleCompare,
                        )
                        BodyShapeActionRow(
                            editorState = editorState,
                            isConnected = isConnected,
                            isSyncInProgress = isSyncInProgress,
                            onRevert = ::handleRevert,
                            onResetNeutral = ::handleResetNeutral,
                            onSyncToGrid = ::handleSyncToGrid,
                        )
                        BodyShapeStatusBanner(
                            hydrated = editorState.hydrated,
                            isConnected = isConnected,
                            syncState = syncState,
                            localStatus = localStatus,
                            syncError = syncError,
                            onRetrySync = ::handleSyncToGrid,
                            onSaveAsNew = { showSaveAsDialog = true },
                        )
                    }
                }
            }

            item(key = "shape_search") {
                ThemedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            pluralStringResource(
                                R.plurals.settings_outfits_appearance_shape_search_placeholder,
                                sexFilteredCount,
                                sexFilteredCount,
                            ),
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            ThemedIconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.testTag("shape_slider_search_clear"),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.settings_outfits_appearance_shape_search_clear_cd),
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
                        .testTag("shape_slider_search"),
                )
            }

            item(key = "shape_category_chips") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("shape_category_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(categories, key = { it }) { category ->
                            val count = allGrouped[category]?.size ?: 0
                            ThemedChip(
                                selected = trimmedQuery.isEmpty() && selectedCategory == category,
                                onClick = {
                                    selectedCategory = category
                                    if (searchQuery.isNotEmpty()) searchQuery = ""
                                },
                                label = { Text("$category ($count)") },
                                modifier = Modifier.testTag("shape_cat_chip_$category"),
                            )
                        }
                    }
                    Text(
                        text = stringResource(BodyShapeEditorLogic.sexFilterCaptionRes(isMale)),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.testTag("shape_sex_filter_caption"),
                    )
                }
            }

            if (grouped.isEmpty()) {
                item(key = "shape_no_matches") {
                    Text(
                        text = stringResource(R.string.settings_outfits_appearance_shape_search_empty, trimmedQuery),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            } else {
                for ((category, sliders) in grouped) {
                    item(key = "shape_cat_$category") {
                        ThemedSectionTitle("$category (${sliders.size})")
                    }
                    items(sliders, key = { it.id }) { spec ->
                        val value = VisualParams.readSlider(editorState.params, spec)
                        val isWearableHover = spec.id == VisualParams.PARAM_ID_HOVER
                        val isModified = editorState.isSliderModifiedFromBaseline(spec)
                        ThemedLabeledSlider(
                            label = if (trimmedQuery.isNotEmpty()) "${spec.label} (${spec.category})" else spec.label,
                            value = value,
                            onValueChange = { nextVal ->
                                val nextState = host.appearanceDraft.onSliderChanged(spec, nextVal, itemId = wornShapeItemId)
                                applyShapePreviewToScene(host, selfId, nextState.previewParams, editedSpec = spec)
                            },
                            onValueChangeFinished = {
                                host.appearanceDraft.onSliderDragFinished()
                            },
                            valueRange = 0f..1f,
                            unit = if (isWearableHover) SliderValueUnit.METERS else SliderValueUnit.PERCENT,
                            valueFormatter = if (isWearableHover) {
                                { normalized ->
                                    val meters = (-2.0f + normalized * 4.0f).let {
                                        if (kotlin.math.abs(it) < 0.016f) 0f else it
                                    }
                                    AccessibleControlsDefaults.formatSignedMeters(meters)
                                }
                            } else {
                                null
                            },
                            enabled = editorState.hydrated,
                            precisionStep = 0.01f,
                            defaultValue = spec.defaultNormalized,
                            allowDirectInput = true,
                            worldInput = host.worldInput,
                            testTagPrefix = "shape_slider_${spec.id}",
                            sliderModifier = Modifier.testTag("shape_slider_${spec.id}"),
                            numericInputConfig = SliderNumericInputConfig(
                                mode = if (isWearableHover) {
                                    SliderNumericInputMode.SIGNED_METERS_2M
                                } else {
                                    SliderNumericInputMode.INTEGER_0_TO_100
                                },
                                worldInput = host.worldInput,
                                onNumericCommit = { committedVal ->
                                    val nextState = host.appearanceDraft.onSliderCommitted(spec, committedVal, itemId = wornShapeItemId)
                                    applyShapePreviewToScene(host, selfId, nextState.previewParams, editedSpec = spec)
                                },
                            ),
                            onResetToBaseline = if (isModified) {
                                {
                                    val nextState = host.appearanceDraft.onResetSliderToBaseline(spec, itemId = wornShapeItemId)
                                    applyShapePreviewToScene(host, selfId, nextState.previewParams, editedSpec = spec)
                                    localStatus = ctx.getString(
                                        R.string.settings_outfits_appearance_reset_slider_status,
                                        spec.label,
                                    )
                                }
                            } else {
                                null
                            },
                            valueChipTestTag = "shape_value_chip_${spec.id}",
                            numericFieldTestTag = "shape_numeric_input_${spec.id}",
                            resetButtonTestTag = "shape_slider_reset_${spec.id}",
                        )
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
        if (showSaveAsDialog) {
            SaveShapeAsDialog(
                host = host,
                initialName = defaultNewShapeName,
                onDismiss = { showSaveAsDialog = false },
                onSave = { chosenName ->
                    showSaveAsDialog = false
                    launchShapeSync(saveAsNew = true, newShapeName = chosenName)
                },
            )
        }
    }
}

@Composable
internal fun BodyShapeHistoryBar(
    editorState: BodyShapeEditorState,
    isSyncInProgress: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleCompare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val undoStateDesc = if (editorState.canUndo) {
        val count = editorState.undoStack.size + if (editorState.dragStartSnapshot != null) 1 else 0
        stringResource(R.string.settings_outfits_appearance_undo_available_state, count)
    } else {
        stringResource(R.string.settings_outfits_appearance_undo_unavailable_state)
    }
    val redoStateDesc = if (editorState.canRedo) {
        stringResource(R.string.settings_outfits_appearance_redo_available_state, editorState.redoStack.size)
    } else {
        stringResource(R.string.settings_outfits_appearance_redo_unavailable_state)
    }
    val compareStateDesc = if (editorState.comparingBaseline) {
        stringResource(R.string.settings_outfits_appearance_compare_active_state)
    } else {
        stringResource(R.string.settings_outfits_appearance_compare_inactive_state)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("shape_history_bar"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedButton(
            onClick = onUndo,
            variant = ThemedButtonVariant.OUTLINED,
            enabled = editorState.canUndo && !isSyncInProgress,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { stateDescription = undoStateDesc }
                .testTag("shape_undo"),
        ) {
            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(4.dp))
            Text(
                text = stringResource(R.string.settings_outfits_appearance_undo),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ThemedButton(
            onClick = onRedo,
            variant = ThemedButtonVariant.OUTLINED,
            enabled = editorState.canRedo && !isSyncInProgress,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { stateDescription = redoStateDesc }
                .testTag("shape_redo"),
        ) {
            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(4.dp))
            Text(
                text = stringResource(R.string.settings_outfits_appearance_redo),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ThemedButton(
            onClick = onToggleCompare,
            variant = if (editorState.comparingBaseline) ThemedButtonVariant.TONAL else ThemedButtonVariant.OUTLINED,
            enabled = editorState.canCompare && !isSyncInProgress,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { stateDescription = compareStateDesc }
                .testTag("shape_compare"),
        ) {
            Icon(Icons.Filled.Compare, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(4.dp))
            Text(
                text = stringResource(R.string.settings_outfits_appearance_compare),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BodyShapeActionRow(
    editorState: BodyShapeEditorState,
    isConnected: Boolean,
    isSyncInProgress: Boolean,
    onRevert: () -> Unit,
    onResetNeutral: () -> Unit,
    onSyncToGrid: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedButton(
            onClick = onRevert,
            variant = ThemedButtonVariant.OUTLINED,
            enabled = editorState.canRevert && !isSyncInProgress,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("shape_revert"),
        ) {
            Text(
                text = stringResource(R.string.settings_outfits_appearance_revert),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ThemedButton(
            onClick = onResetNeutral,
            variant = ThemedButtonVariant.OUTLINED,
            enabled = editorState.hydrated && !isSyncInProgress,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("shape_reset_defaults"),
        ) {
            Text(
                text = stringResource(R.string.settings_outfits_appearance_reset_neutral),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ThemedButton(
            onClick = onSyncToGrid,
            enabled = editorState.hydrated && isConnected && !isSyncInProgress,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("shape_sync_grid"),
        ) {
            if (isSyncInProgress) {
                CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
            } else {
                Icon(Icons.Filled.CloudDone, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.size(6.dp))
            Text(
                text = stringResource(R.string.settings_outfits_appearance_sync_to_grid),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BodyShapeStatusBanner(
    hydrated: Boolean,
    isConnected: Boolean,
    syncState: AppearanceSyncState,
    localStatus: String?,
    syncError: String?,
    onRetrySync: () -> Unit,
    onSaveAsNew: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    if (!hydrated) {
        val hydratingText = stringResource(R.string.settings_outfits_appearance_hydrating_shape)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .testTag("shape_hydrating_status")
                .linkpointPoliteStatus(hydratingText, mergeDescendants = true),
        ) {
            CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
            Text(
                text = hydratingText,
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }
    }
    val activeError = syncError ?: (syncState as? AppearanceSyncState.Failed)?.message
    when {
        syncState is AppearanceSyncState.Uploading || syncState is AppearanceSyncState.Baking -> {
            val progressText = if (syncState is AppearanceSyncState.Uploading) {
                stringResource(R.string.settings_outfits_appearance_shape_uploading)
            } else {
                stringResource(R.string.settings_outfits_appearance_shape_baking)
            }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("shape_sync_progress_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .linkpointPoliteStatus(progressText, mergeDescendants = true),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CrystalLoader(
                        modifier = Modifier.size(16.dp),
                        variant = CrystalLoaderVariant.Inline,
                    )
                    Text(
                        text = progressText,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.primary,
                    )
                }
            }
        }

        syncState is AppearanceSyncState.Failed || activeError != null -> {
            val errorText = activeError ?: (syncState as AppearanceSyncState.Failed).message
            val requiresSaveAsNew = (syncState as? AppearanceSyncState.Failed)?.requiresSaveAsNew == true
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.errorContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("shape_sync_error_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = cs.error,
                    )
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier
                            .weight(1f)
                            .linkpointPoliteStatus(),
                    )
                    if (requiresSaveAsNew) {
                        ThemedButton(
                            onClick = onSaveAsNew,
                            enabled = hydrated && isConnected,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("shape_error_save_as_new"),
                        ) {
                            Text(stringResource(R.string.settings_outfits_appearance_save_as_new_shape))
                        }
                    } else {
                        ThemedButton(
                            onClick = onRetrySync,
                            enabled = hydrated && isConnected,
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("shape_sync_retry_button"),
                        ) {
                            Text(stringResource(R.string.settings_outfits_appearance_retry))
                        }
                    }
                }
            }
        }

        !isConnected -> {
            val disconnectedMessage = stringResource(R.string.settings_outfits_appearance_shape_disconnected)
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.errorContainer.copy(alpha = 0.25f),
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("shape_disconnected_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = cs.error,
                    )
                    Text(
                        text = disconnectedMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier
                            .weight(1f)
                            .linkpointPoliteStatus(),
                    )
                }
            }
        }

        syncState is AppearanceSyncState.Succeeded -> {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("shape_sync_success_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .linkpointPoliteStatus(syncState.message, mergeDescendants = true),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.CloudDone,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = cs.primary,
                    )
                    Text(
                        text = syncState.message,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                    )
                }
            }
        }
    }
    localStatus?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.labelMedium,
            color = cs.primary,
            modifier = Modifier.linkpointPoliteStatus(),
        )
    }
}

/**
 * Dockable half-sheet Body Shape Studio overlaid at the bottom of [WorldScreen] so residents can
 * orbit and view live 3D avatar morphs in the upper viewport while adjusting sliders below.
 */
@Composable
fun BodyShapeStudioSheet(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val selfId = host.session.selfId
    val editorState by host.appearanceDraft.state.collectAsState()
    val canUndoShape by host.appearanceDraft.canUndo.collectAsState()
    val canRedoShape by host.appearanceDraft.canRedo.collectAsState()
    val syncState by host.session.appearanceSyncState.collectAsState()
    var localExpanded by rememberSaveable { mutableStateOf(true) }
    val expanded = collapsedOverride?.let { !it } ?: localExpanded
    val toggleExpanded: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localExpanded = !localExpanded
        }
    }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val requestClose = {
        when {
            syncState.isActive -> Unit
            editorState.hasAnyDirty -> showDiscardConfirm = true
            else -> onClose()
        }
    }
    val sheetModifier = if (expanded) {
        modifier
            .fillMaxWidth()
            .then(if (embeddedInSheet) Modifier else Modifier.fillMaxHeight(0.55f))
            .testTag("body_shape_studio_sheet")
    } else {
        modifier
            .fillMaxWidth()
            .testTag("body_shape_studio_sheet")
    }

    ThemedToolPanel(
        title = stringResource(R.string.settings_outfits_appearance_body_shape_studio),
        accentColor = cs.primary,
        onClose = requestClose,
        closeTestTag = "shape_sheet_close",
        closeContentDescription = stringResource(R.string.settings_outfits_appearance_close_sheet),
        showBody = expanded,
        headerActions = {
            ThemedUndoRedoHeaderActions(
                canUndo = canUndoShape && !syncState.isActive,
                canRedo = canRedoShape && !syncState.isActive,
                onUndo = {
                    host.appearanceDraft.undo()?.let { restored ->
                        applyShapePreviewToScene(host, selfId, restored.previewParams)
                    }
                },
                onRedo = {
                    host.appearanceDraft.redo()?.let { restored ->
                        applyShapePreviewToScene(host, selfId, restored.previewParams)
                    }
                },
                undoTestTag = "shape_sheet_undo_button",
                redoTestTag = "shape_sheet_redo_button",
            )
            ThemedIconButton(
                onClick = toggleExpanded,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("shape_sheet_toggle"),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                    contentDescription = stringResource(
                        if (expanded) {
                            R.string.settings_outfits_appearance_collapse_sheet
                        } else {
                            R.string.settings_outfits_appearance_expand_sheet
                        },
                    ),
                )
            }
        },
        embeddedInSheet = embeddedInSheet,
        modifier = sheetModifier,
    ) {
        BodyShapeStudioContent(
            host = host,
            compactHeader = true,
            modifier = Modifier.weight(1f),
        )
    }

    if (showDiscardConfirm) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.settings_outfits_shape_discard_title),
            message = stringResource(R.string.settings_outfits_shape_discard_body),
            confirmLabel = stringResource(R.string.world_lsl_script_editor_discard_confirm),
            dismissLabel = stringResource(R.string.world_lsl_script_editor_discard_keep),
            onConfirm = {
                showDiscardConfirm = false
                val reverted = host.appearanceDraft.onDiscardAll()
                applyShapePreviewToScene(host, selfId, reverted.params)
                onClose()
            },
            onDismiss = { showDiscardConfirm = false },
            confirmTestTag = "shape_sheet_discard_confirm",
            dismissTestTag = "shape_sheet_discard_cancel",
        )
    }
}
