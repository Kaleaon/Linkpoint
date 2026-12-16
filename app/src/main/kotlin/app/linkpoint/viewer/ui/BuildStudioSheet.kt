package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.NotecardEmbeddedItem
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.PrimPreset
import app.linkpoint.core.model.ScriptRunStatus
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.BLANK_MATERIAL_ASSET_ID
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialEdit
import app.linkpoint.core.scene.MaterialFaceState
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.resolveEditorState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.UnpackProgressState
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AsyncActionFeedback
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.EditHistoryStack
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointInlineStatusBanner
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFilledTonalIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.ThemedUndoRedoHeaderActions
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

enum class BuildStudioTab(
    val label: String,
) {
    CREATE("Create"),
    OBJECT("Object"),
    PERMISSIONS("Perms"),
    SHAPE("Shape"),
    TEXTURE("Texture"),
    CONTENTS("Contents"),
    FEATURES("Features"),
}

internal enum class BuildEditKind {
    TRANSFORM,
    SHAPE,
}

internal data class BuildObjectSnapshot(
    val position: Vec3,
    val rotationEulerDeg: Vec3,
    val scale: Vec3,
    val params: PrimParams,
    val kind: BuildEditKind,
)

private data class BuildTransformErrors(
    val px: String? = null,
    val py: String? = null,
    val pz: String? = null,
    val sx: String? = null,
    val sy: String? = null,
    val sz: String? = null,
    val rx: String? = null,
    val ry: String? = null,
    val rz: String? = null,
)

internal data class AxisStepOption(
    val step: Float,
    val label: String,
)

private val POSITION_SIZE_STEPS = listOf(
    AxisStepOption(0.01f, "0.01m"),
    AxisStepOption(0.05f, "0.05m"),
    AxisStepOption(0.1f, "0.1m"),
    AxisStepOption(1f, "1m"),
)

private val ROTATION_STEPS = listOf(
    AxisStepOption(1f, "1°"),
    AxisStepOption(15f, "15°"),
    AxisStepOption(45f, "45°"),
)

internal fun nudgeAxisDecimal(
    raw: String,
    delta: Float,
    decimals: Int,
    range: ClosedFloatingPointRange<Float>? = null,
): String {
    val current = LocaleFormatters.parseDecimalFloat(raw) ?: 0f
    val unclamped = current + delta
    val next = if (range != null) unclamped.coerceIn(range.start, range.endInclusive) else unclamped
    return LocaleFormatters.formatDecimal(next, decimals = decimals)
}

internal fun filterAddToTaskInventoryCandidates(
    inventoryState: InventoryState,
    query: String,
): List<InventoryItem> {
    val all =
        inventoryState.items.values
            .flatten()
            .filterNot { it.isLink || inventoryState.isItemInTrash(it) }
    val q = query.trim()
    val filtered =
        if (q.isEmpty()) {
            all
        } else {
            all.filter {
                it.name.contains(q, ignoreCase = true) ||
                    InventoryActionLogic.assetTypeLabel(it.assetType).contains(q, ignoreCase = true)
            }
        }
    return filtered.sortedBy { it.name.lowercase() }.take(80)
}

@Composable
private fun TransformSectionHeader(
    title: String,
    copyContentDescription: String,
    pasteContentDescription: String,
    pasteEnabled: Boolean,
    copyTag: String,
    pasteTag: String,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ThemedSectionTitle(
            title = title,
            modifier = Modifier.weight(1f),
        )
        ThemedIconButton(
            onClick = onCopy,
            modifier = Modifier.testTag(copyTag),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = copyContentDescription,
                modifier = Modifier.size(18.dp),
            )
        }
        ThemedIconButton(
            onClick = onPaste,
            enabled = pasteEnabled,
            modifier = Modifier.testTag(pasteTag),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentPaste,
                contentDescription = pasteContentDescription,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Full Second Life / OpenSim Build Studio panel:
 * - Create / Rez primitives in front of the avatar + Multi-select & Link/Delink
 * - Object transforms (Position, Size, Rotation deg), Quick Permissions, flags, For Sale
 * - Permissions (Group, Everyone, Next Owner) with SL permission mask guardrails
 * - Shape parameters (cuts, hollow, twist, taper, shear, revolutions)
 * - Face Texture & Material parameters (UUID, RGBA tint, repeat U/V, offset U/V, rotation, glow, fullbright)
 * - Contents (Task Inventory: New Script, Add Item, Edit Script, Read Notecard, Remove)
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BuildStudioSheet(
    host: ViewerHost,
    selectedObject: SimObject?,
    modifier: Modifier = Modifier,
    initialFaceIndex: Int = -1,
    initialTab: BuildStudioTab = if (selectedObject == null) BuildStudioTab.CREATE else BuildStudioTab.OBJECT,
    multiSelectEnabled: Boolean = false,
    selectedLocalIds: List<Long> = selectedObject?.let { listOf(it.localId) } ?: emptyList(),
    editLinkedEnabled: Boolean = false,
    onToggleMultiSelect: (Boolean) -> Unit = {},
    onToggleEditLinked: (Boolean) -> Unit = {},
    onSelectObject: (SimObject) -> Unit = {},
    onLinkSelected: () -> Unit = {},
    onClearMultiSelect: () -> Unit = {},
    onClose: () -> Unit,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val performHaptic = rememberHapticPerformer()
    val sessionState by session.state.collectAsState()
    val isConnected = sessionState == ConnectionState.CONNECTED
    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)
    val undoAppliedMsg = stringResource(R.string.world_build_undo_applied)
    val redoAppliedMsg = stringResource(R.string.world_build_redo_applied)
    val propsMap by session.objectProperties.collectAsState()
    val taskInventories by session.taskInventories.collectAsState()
    val taskInventoryStates by session.taskInventoryStates.collectAsState()
    val scriptStatusMap by session.scriptRunningStates.collectAsState()
    val inventoryState by session.inventory.collectAsState()
    val capabilities by session.capabilities.collectAsState()
    val sceneStructuralRevision by session.scene.structuralRevision.collectAsState()

    val liveSelectedObject =
        remember(selectedObject, sceneStructuralRevision) {
            selectedObject?.let { session.scene.get(it.localId) ?: it }
        }
    val linksetMembers =
        remember(liveSelectedObject?.localId, liveSelectedObject?.parentId, sceneStructuralRevision) {
            if (liveSelectedObject == null) {
                emptyList()
            } else {
                session.scene.linksetMembers(liveSelectedObject)
            }
        }
    val isChildPrim = (liveSelectedObject?.parentId ?: 0L) != 0L

    val objId = selectedObject?.fullId
    val inspectInfo = if (objId != null) propsMap[objId] else null
    var showDeleteConfirm by remember(selectedObject?.localId) { mutableStateOf(false) }

    val availableTabs =
        if (selectedObject == null) {
            listOf(BuildStudioTab.CREATE)
        } else {
            listOf(
                BuildStudioTab.CREATE,
                BuildStudioTab.OBJECT,
                BuildStudioTab.PERMISSIONS,
                BuildStudioTab.SHAPE,
                BuildStudioTab.TEXTURE,
                BuildStudioTab.CONTENTS,
                BuildStudioTab.FEATURES,
            )
        }
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    LaunchedEffect(selectedObject?.localId, initialTab) {
        val target = if (initialTab in availableTabs) initialTab else availableTabs.first()
        host.subViews.select(app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD, target.name.lowercase())
    }
    val activeBuildId = subViewSelections[app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD]
    val activeTab =
        availableTabs.firstOrNull { it.name.equals(activeBuildId, ignoreCase = true) }
            ?: availableTabs.first()
    var status by remember { mutableStateOf<BuildStudioStatus?>(null) }

    fun setStatus(
        message: String,
        isError: Boolean = false,
    ) {
        status = BuildStudioStatus(message = message, isError = isError)
    }
    var activeAssetPicker by remember { mutableStateOf<AssetPickerRequest?>(null) }
    val unpackProgress by host.unpackProgress.collectAsState()
    var localCopyWearError by remember(selectedObject?.localId) {
        mutableStateOf<String?>(null)
    }
    val copyWearFeedback: AsyncActionFeedback = when (val progress = unpackProgress) {
        is UnpackProgressState.Working -> AsyncActionFeedback.Running(progress.stepLabel)
        is UnpackProgressState.Done -> AsyncActionFeedback.Success(progress.summary)
        is UnpackProgressState.Unconfirmed -> AsyncActionFeedback.Error(progress.reason)
        is UnpackProgressState.Error -> AsyncActionFeedback.Error(progress.reason)
        UnpackProgressState.Idle -> localCopyWearError?.let { AsyncActionFeedback.Error(it) } ?: AsyncActionFeedback.Idle
    }
    val copyingContents = copyWearFeedback is AsyncActionFeedback.Running
    var pendingDeleteItem by remember { mutableStateOf<TaskInventoryItem?>(null) }
    var editingScript by remember { mutableStateOf<TaskInventoryItem?>(null) }
    var readingNotecard by remember(selectedObject?.localId, objId) { mutableStateOf<TaskInventoryItem?>(null) }
    var notecardBody by remember(selectedObject?.localId, objId) { mutableStateOf<String?>(null) }
    var notecardEmbeddedItems by remember(selectedObject?.localId, objId) {
        mutableStateOf<List<NotecardEmbeddedItem>>(emptyList())
    }
    var notecardLoading by remember(selectedObject?.localId, objId) { mutableStateOf(false) }
    var notecardError by remember(selectedObject?.localId, objId) { mutableStateOf<String?>(null) }
    var notecardReloadNonce by remember(selectedObject?.localId, objId) { mutableIntStateOf(0) }
    var showAddItemDialog by remember { mutableStateOf(false) }
    var pendingNoCopyAddItem by remember { mutableStateOf<InventoryItem?>(null) }

    LaunchedEffect(objId, readingNotecard?.itemId, notecardReloadNonce) {
        val card = readingNotecard ?: return@LaunchedEffect
        val taskId = objId ?: run {
            notecardLoading = false
            notecardError = "Object ID is unavailable."
            return@LaunchedEffect
        }
        notecardLoading = true
        notecardError = null
        notecardBody = null
        notecardEmbeddedItems = emptyList()
        try {
            val parsed = session.fetchTaskNotecard(
                taskId = taskId,
                itemId = card.itemId,
                ownerId = card.ownerId,
                assetId = card.assetId,
            )
            notecardBody = parsed.bodyText
            notecardEmbeddedItems = parsed.embeddedItems
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notecardError = e.message?.takeIf { it.isNotBlank() } ?: "Could not load notecard."
        } finally {
            notecardLoading = false
        }
    }

    LaunchedEffect(selectedObject?.localId, activeTab, isConnected) {
        if (isConnected && selectedObject != null && activeTab == BuildStudioTab.CONTENTS) {
            val _ = runConnectedSessionAction(session) {
                session.requestTaskInventory(selectedObject.localId)
            }
        }
    }

    val effectiveSelectedIds =
        remember(selectedLocalIds, selectedObject?.localId) {
            when {
                selectedLocalIds.isNotEmpty() -> selectedLocalIds
                selectedObject != null -> listOf(selectedObject.localId)
                else -> emptyList()
            }
        }
    val canLink = effectiveSelectedIds.size >= 2
    val rootLocalId = effectiveSelectedIds.lastOrNull() ?: selectedObject?.localId

    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    val initialEuler = remember(selectedObject?.localId, selectedObject?.rotation) {
        selectedObject?.rotation?.toEulerDegrees() ?: Vec3.ZERO
    }
    var px by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(selectedObject?.position?.x ?: 0f, decimals = 3))
    }
    var py by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(selectedObject?.position?.y ?: 0f, decimals = 3))
    }
    var pz by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(selectedObject?.position?.z ?: 0f, decimals = 3))
    }
    var sx by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(selectedObject?.scale?.x ?: 0.5f, decimals = 3))
    }
    var sy by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(selectedObject?.scale?.y ?: 0.5f, decimals = 3))
    }
    var sz by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(selectedObject?.scale?.z ?: 0.5f, decimals = 3))
    }
    var rx by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(initialEuler.x, decimals = 1))
    }
    var ry by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(initialEuler.y, decimals = 1))
    }
    var rz by remember(selectedObject?.localId) {
        mutableStateOf(LocaleFormatters.formatDecimal(initialEuler.z, decimals = 1))
    }
    var transformErrors by remember(selectedObject?.localId) { mutableStateOf(BuildTransformErrors()) }
    var shapeParams by remember(selectedObject?.localId) {
        mutableStateOf(selectedObject?.params ?: PrimParams())
    }
    var lastAppliedSnapshot by remember(selectedObject?.localId) {
        mutableStateOf(
            selectedObject?.let { obj ->
                BuildObjectSnapshot(
                    position = obj.position,
                    rotationEulerDeg = obj.rotation.toEulerDegrees(),
                    scale = obj.scale,
                    params = obj.params,
                    kind = BuildEditKind.TRANSFORM,
                )
            },
        )
    }
    val historyByObject = remember { mutableMapOf<Long, EditHistoryStack<BuildObjectSnapshot>>() }
    var historyRevision by remember(selectedObject?.localId) { mutableIntStateOf(0) }
    val activeHistory = selectedObject?.let { obj ->
        historyByObject.getOrPut(obj.localId) { EditHistoryStack() }
    }
    val canUndoBuild = remember(activeHistory, historyRevision) { activeHistory?.canUndo == true }
    val canRedoBuild = remember(activeHistory, historyRevision) { activeHistory?.canRedo == true }

    fun applySnapshotToFields(snapshot: BuildObjectSnapshot) {
        px = LocaleFormatters.formatDecimal(snapshot.position.x, decimals = 3)
        py = LocaleFormatters.formatDecimal(snapshot.position.y, decimals = 3)
        pz = LocaleFormatters.formatDecimal(snapshot.position.z, decimals = 3)
        sx = LocaleFormatters.formatDecimal(snapshot.scale.x, decimals = 3)
        sy = LocaleFormatters.formatDecimal(snapshot.scale.y, decimals = 3)
        sz = LocaleFormatters.formatDecimal(snapshot.scale.z, decimals = 3)
        rx = LocaleFormatters.formatDecimal(snapshot.rotationEulerDeg.x, decimals = 1)
        ry = LocaleFormatters.formatDecimal(snapshot.rotationEulerDeg.y, decimals = 1)
        rz = LocaleFormatters.formatDecimal(snapshot.rotationEulerDeg.z, decimals = 1)
        transformErrors = BuildTransformErrors()
        shapeParams = snapshot.params
        lastAppliedSnapshot = snapshot
    }

    fun replaySnapshotToSimulator(
        localId: Long,
        replayKind: BuildEditKind,
        target: BuildObjectSnapshot,
    ): Boolean = runConnectedSessionAction(
        session = session,
        disconnectedMessage = disconnectedMsg,
        onDisconnected = {
            performHaptic(HapticEffect.REJECT)
            setStatus(it, isError = true)
        },
    ) {
        when (replayKind) {
            BuildEditKind.TRANSFORM -> {
                val packedRot = Quat.fromEulerDegrees(
                    xDeg = target.rotationEulerDeg.x,
                    yDeg = target.rotationEulerDeg.y,
                    zDeg = target.rotationEulerDeg.z,
                ).toPackedXyz()
                session.editObjectTransform(
                    localId = localId,
                    position = target.position,
                    rotationXyz = packedRot,
                    scale = target.scale,
                )
            }

            BuildEditKind.SHAPE -> {
                session.updateObjectShape(localId, target.params)
            }
        }
    }

    fun handleBuildUndo() {
        val obj = selectedObject ?: return
        val history = activeHistory ?: return
        if (!history.canUndo) return
        if (!isConnected) {
            performHaptic(HapticEffect.REJECT)
            setStatus(disconnectedMsg, isError = true)
            return
        }
        val leaving = history.current ?: return
        val target = history.undo() ?: return
        if (replaySnapshotToSimulator(obj.localId, leaving.kind, target)) {
            applySnapshotToFields(target)
            historyRevision += 1
            setStatus(undoAppliedMsg)
        } else {
            val _ = history.redo()
        }
    }

    fun handleBuildRedo() {
        val obj = selectedObject ?: return
        val history = activeHistory ?: return
        if (!history.canRedo) return
        if (!isConnected) {
            performHaptic(HapticEffect.REJECT)
            setStatus(disconnectedMsg, isError = true)
            return
        }
        val target = history.redo() ?: return
        if (replaySnapshotToSimulator(obj.localId, target.kind, target)) {
            applySnapshotToFields(target)
            historyRevision += 1
            setStatus(redoAppliedMsg)
        } else {
            val _ = history.undo()
        }
    }

    ThemedToolPanel(
        title =
        if (selectedObject ==
            null
        ) {
            "Build Studio"
        } else {
            (inspectInfo?.name?.ifBlank { null } ?: "Prim #${selectedObject.localId}")
        },
        subtitle =
        if (liveSelectedObject == null) {
            "Create & Rez Primitives"
        } else {
            val formattedX = LocaleFormatters.formatDecimal(liveSelectedObject.position.x, decimals = 1)
            val formattedY = LocaleFormatters.formatDecimal(liveSelectedObject.position.y, decimals = 1)
            val formattedZ = LocaleFormatters.formatDecimal(liveSelectedObject.position.z, decimals = 1)
            if (isChildPrim) {
                stringResource(
                    R.string.world_build_studio_local_offset_subtitle,
                    formattedX,
                    formattedY,
                    formattedZ,
                )
            } else {
                stringResource(
                    R.string.world_build_studio_region_pos_subtitle,
                    formattedX,
                    formattedY,
                    formattedZ,
                )
            }
        },
        accentColor = cs.primary,
        onClose = onClose,
        showBody = !collapsed,
        headerActions = {
            ThemedUndoRedoHeaderActions(
                canUndo = selectedObject != null && canUndoBuild,
                canRedo = selectedObject != null && canRedoBuild,
                onUndo = ::handleBuildUndo,
                onRedo = ::handleBuildRedo,
                undoTestTag = "build_studio_undo_button",
                redoTestTag = "build_studio_redo_button",
            )
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = toggleCollapsed,
                testTag = "build_studio_collapse_toggle",
            )
        },
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("build_studio_sheet"),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(testTag = "build_reconnecting_banner")
        }

        // Pinned compact single-row multi-select / Link & Delink strip
        if (selectedObject != null || multiSelectEnabled || effectiveSelectedIds.isNotEmpty()) {
            Surface(
                color = cs.surfaceContainerLow,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().testTag("build_multiselect_bar"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val summaryText =
                        if (rootLocalId != null) {
                            val count = effectiveSelectedIds.size.coerceAtLeast(1)
                            pluralStringResource(
                                R.plurals.world_build_studio_selection_summary,
                                count,
                                count,
                                rootLocalId,
                            )
                        } else {
                            stringResource(R.string.world_build_studio_multi_select)
                        }
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedButton(
                            enabled = isConnected && canLink,
                            onClick = {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        onLinkSelected()
                                    }
                                ) {
                                    setStatus("Linked ${effectiveSelectedIds.size} prims (root #$rootLocalId)")
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_bar_link"),
                        ) {
                            Text(stringResource(R.string.world_build_studio_link))
                        }
                        ThemedButton(
                            enabled = isConnected && selectedObject != null,
                            onClick = {
                                val ids =
                                    if (effectiveSelectedIds.isNotEmpty()) {
                                        effectiveSelectedIds
                                    } else {
                                        listOfNotNull(
                                            selectedObject?.localId,
                                        )
                                    }
                                if (ids.isNotEmpty()) {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { setStatus(it, isError = true) },
                                        ) {
                                            session.delinkObjects(ids)
                                        }
                                    ) {
                                        setStatus("Delink requested")
                                    }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_bar_delink"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.world_build_studio_delink))
                        }
                    }
                }
            }
        }

        // Compact Edit linked toggle and Previous/Next part stepper for multi-prim linksets
        if (liveSelectedObject != null && linksetMembers.size >= 2) {
            val activePartIndex =
                linksetMembers
                    .indexOfFirst { it.localId == liveSelectedObject.localId }
                    .coerceAtLeast(0)
            val partBadgeText =
                if (activePartIndex == 0) {
                    stringResource(R.string.world_build_studio_part_root_badge, linksetMembers.size)
                } else {
                    stringResource(
                        R.string.world_build_studio_part_child_badge,
                        activePartIndex + 1,
                        linksetMembers.size,
                    )
                }
            Surface(
                color = cs.surfaceContainerLow,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().testTag("build_edit_linked_bar"),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ThemedSwitchRow(
                        title = stringResource(R.string.world_build_studio_edit_linked),
                        checked = editLinkedEnabled,
                        onCheckedChange = onToggleEditLinked,
                        modifier = Modifier.testTag("build_edit_linked_toggle"),
                    )
                    if (editLinkedEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedFilledTonalIconButton(
                                onClick = {
                                    val prevIndex = (activePartIndex - 1 + linksetMembers.size) % linksetMembers.size
                                    onSelectObject(linksetMembers[prevIndex])
                                },
                                modifier = Modifier.testTag("build_edit_linked_prev"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = stringResource(R.string.world_build_studio_prev_part),
                                )
                            }
                            Text(
                                text = partBadgeText,
                                style = MaterialTheme.typography.labelLarge,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp).testTag("build_edit_linked_badge"),
                            )
                            ThemedFilledTonalIconButton(
                                onClick = {
                                    val nextIndex = (activePartIndex + 1) % linksetMembers.size
                                    onSelectObject(linksetMembers[nextIndex])
                                },
                                modifier = Modifier.testTag("build_edit_linked_next"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = stringResource(R.string.world_build_studio_next_part),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (availableTabs.size > 1) {
            val entries =
                availableTabs.mapIndexed { idx, tab ->
                    val tabLabel =
                        when (tab) {
                            BuildStudioTab.CREATE -> stringResource(R.string.world_build_studio_tab_create)
                            BuildStudioTab.OBJECT -> stringResource(R.string.world_build_studio_tab_object)
                            BuildStudioTab.PERMISSIONS -> stringResource(R.string.world_build_studio_tab_perms)
                            BuildStudioTab.SHAPE -> stringResource(R.string.world_build_studio_tab_shape)
                            BuildStudioTab.TEXTURE -> stringResource(R.string.world_build_studio_tab_texture)
                            BuildStudioTab.CONTENTS -> stringResource(R.string.world_build_studio_tab_contents)
                            BuildStudioTab.FEATURES -> stringResource(R.string.world_build_studio_tab_features)
                        }
                    app.linkpoint.viewer.SubViewEntry(
                        id = tab.name.lowercase(),
                        label = tabLabel,
                        shortLabel = tab.label.take(3).uppercase(),
                        code = "0${idx + 1}",
                    )
                }
            app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar(
                entries = entries,
                selectedId = activeTab.name.lowercase(),
                onSelect = { id ->
                    host.subViews.select(app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD, id)
                },
                scrollable = true,
                testTagProvider = { entry -> "build_tab_${entry.id}" },
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (activeTab) {
                BuildStudioTab.CREATE -> {
                    ThemedSectionTitle("Rez New Primitive (2m Ahead)")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (preset in PrimPreset.entries) {
                            ThemedHudChip(
                                label = preset.label,
                                icon = Icons.Filled.AddBox,
                                enabled = isConnected,
                                onClick = {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { setStatus(it, isError = true) },
                                        ) {
                                            session.rezPrim(preset)
                                        }
                                    ) {
                                        setStatus("Rezzed ${preset.label} 2m ahead")
                                    }
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("build_rez_${preset.name.lowercase()}"),
                            )
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    ThemedSectionTitle("Multi-Select & Linking")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedHudChip(
                            label = stringResource(R.string.world_build_studio_multi_select),
                            icon = Icons.Filled.SelectAll,
                            checked = multiSelectEnabled,
                            onClick = {
                                val next = !multiSelectEnabled
                                onToggleMultiSelect(next)
                                setStatus(
                                    if (next) {
                                        "Multi-select on: tap prims in viewport (last tapped is root)"
                                    } else {
                                        "Multi-select off"
                                    },
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_multi_select_toggle"),
                        )
                        if (canLink) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_build_studio_link),
                                icon = Icons.Filled.Link,
                                active = true,
                                enabled = isConnected,
                                onClick = {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { setStatus(it, isError = true) },
                                        ) {
                                            onLinkSelected()
                                        }
                                    ) {
                                        setStatus("Linked ${effectiveSelectedIds.size} prims (root #$rootLocalId)")
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_link"),
                            )
                        }
                        if (effectiveSelectedIds.size > 1) {
                            ThemedHudChip(
                                label = stringResource(R.string.world_build_studio_clear_selection),
                                icon = Icons.Filled.Refresh,
                                onClick = {
                                    onClearMultiSelect()
                                    setStatus("Cleared multi-select")
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("build_clear_multiselect"),
                            )
                        }
                    }
                    if (selectedObject != null) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        ThemedSectionTitle("Selected Object Actions")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedHudChip(
                                label = "Duplicate",
                                icon = Icons.Filled.ContentCopy,
                                enabled = isConnected,
                                onClick = {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { setStatus(it, isError = true) },
                                        ) {
                                            session.duplicateObject(selectedObject.localId)
                                        }
                                    ) {
                                        setStatus("Duplicated object")
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_duplicate"),
                            )
                            ThemedHudChip(
                                label = stringResource(R.string.world_build_studio_delink),
                                icon = Icons.Filled.LinkOff,
                                enabled = isConnected,
                                onClick = {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { setStatus(it, isError = true) },
                                        ) {
                                            session.delinkObjects(listOf(selectedObject.localId))
                                        }
                                    ) {
                                        setStatus("Delink requested")
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_delink"),
                            )
                            ThemedHudChip(
                                label = "Delete",
                                icon = Icons.Filled.Delete,
                                accent = cs.error,
                                enabled = isConnected,
                                onClick = { showDeleteConfirm = true },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_delete"),
                            )
                        }
                    }
                }

                BuildStudioTab.OBJECT -> {
                    if (selectedObject != null) {
                        var name by remember(selectedObject.localId, inspectInfo?.name) {
                            mutableStateOf(inspectInfo?.name ?: "Object #${selectedObject.localId}")
                        }
                        var desc by remember(selectedObject.localId, inspectInfo?.description) {
                            mutableStateOf(inspectInfo?.description.orEmpty())
                        }
                        val invalidNumberMsg = stringResource(R.string.world_build_studio_invalid_number_error)
                        val fixInvalidNumbersStatus =
                            stringResource(R.string.world_build_studio_fix_invalid_numbers_status)

                        var physics by remember(selectedObject.localId) {
                            mutableStateOf((selectedObject.updateFlags and 0x00000001L) != 0L)
                        }
                        var phantom by remember(selectedObject.localId) {
                            mutableStateOf((selectedObject.updateFlags and 0x00000400L) != 0L)
                        }
                        var temporary by remember(selectedObject.localId) {
                            mutableStateOf((selectedObject.updateFlags and 0x00000010L) != 0L)
                        }
                        var castShadows by remember(selectedObject.localId) {
                            mutableStateOf((selectedObject.updateFlags and 0x00800000L) != 0L)
                        }
                        var saleType by remember(selectedObject.localId, inspectInfo?.saleType) {
                            mutableIntStateOf(inspectInfo?.saleType ?: 0)
                        }
                        var salePrice by remember(selectedObject.localId, inspectInfo?.salePrice) {
                            mutableStateOf(
                                (
                                    inspectInfo?.salePrice
                                        ?: 0
                                    ).toString(),
                            )
                        }

                        ThemedTextField(
                            value = name,
                            onValueChange = { name = it.take(63) },
                            label = { Text(stringResource(R.string.world_build_studio_name)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput),
                        )
                        ThemedTextField(
                            value = desc,
                            onValueChange = { desc = it.take(127) },
                            label = { Text(stringResource(R.string.world_build_studio_description)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput),
                        )
                        ThemedButton(
                            enabled = isConnected,
                            onClick = {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.renameObject(selectedObject.localId, name, desc)
                                    }
                                ) {
                                    setStatus("Saved object info")
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_save_meta"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) { Text(stringResource(R.string.world_build_studio_update_name_description)) }

                        val transformClipboard by host.buildTransformClipboard.collectAsState()
                        val copiedPosStatus = stringResource(R.string.world_build_studio_position_copied)
                        val pastedPosStatus = stringResource(R.string.world_build_studio_position_pasted)
                        val copiedSizeStatus = stringResource(R.string.world_build_studio_size_copied)
                        val pastedSizeStatus = stringResource(R.string.world_build_studio_size_pasted)
                        val copiedRotStatus = stringResource(R.string.world_build_studio_rotation_copied)
                        val pastedRotStatus = stringResource(R.string.world_build_studio_rotation_pasted)

                        TransformSectionHeader(
                            title =
                            stringResource(
                                if (isChildPrim) {
                                    R.string.world_build_studio_local_offset_section
                                } else {
                                    R.string.world_build_studio_region_pos_section
                                },
                            ),
                            copyContentDescription = stringResource(R.string.world_build_studio_copy_position_cd),
                            pasteContentDescription = stringResource(R.string.world_build_studio_paste_position_cd),
                            pasteEnabled = transformClipboard.position != null,
                            copyTag = "build_copy_pos",
                            pasteTag = "build_paste_pos",
                            onCopy = {
                                val parsedPx = LocaleFormatters.parseDecimalFloat(px)
                                val parsedPy = LocaleFormatters.parseDecimalFloat(py)
                                val parsedPz = LocaleFormatters.parseDecimalFloat(pz)
                                transformErrors = transformErrors.copy(
                                    px = if (parsedPx == null) invalidNumberMsg else null,
                                    py = if (parsedPy == null) invalidNumberMsg else null,
                                    pz = if (parsedPz == null) invalidNumberMsg else null,
                                )
                                if (parsedPx == null || parsedPy == null || parsedPz == null) {
                                    setStatus(fixInvalidNumbersStatus, isError = true)
                                } else {
                                    host.buildTransformClipboard.value =
                                        host.buildTransformClipboard.value.copy(
                                            position = Vec3(parsedPx, parsedPy, parsedPz),
                                        )
                                    setStatus(copiedPosStatus)
                                }
                            },
                            onPaste = {
                                val copied = transformClipboard.position ?: return@TransformSectionHeader
                                px = LocaleFormatters.formatDecimal(copied.x, decimals = 3)
                                py = LocaleFormatters.formatDecimal(copied.y, decimals = 3)
                                pz = LocaleFormatters.formatDecimal(copied.z, decimals = 3)
                                transformErrors = transformErrors.copy(px = null, py = null, pz = null)
                                setStatus(pastedPosStatus)
                            },
                        )
                        ResponsiveAxisTripleRow(
                            firstValue = px,
                            onFirstChange = {
                                px = it
                                if (transformErrors.px != null) transformErrors = transformErrors.copy(px = null)
                            },
                            firstLabel = "X",
                            secondValue = py,
                            onSecondChange = {
                                py = it
                                if (transformErrors.py != null) transformErrors = transformErrors.copy(py = null)
                            },
                            secondLabel = "Y",
                            thirdValue = pz,
                            onThirdChange = {
                                pz = it
                                if (transformErrors.pz != null) transformErrors = transformErrors.copy(pz = null)
                            },
                            thirdLabel = "Z",
                            host = host,
                            firstTag = "build_pos_x",
                            secondTag = "build_pos_y",
                            thirdTag = "build_pos_z",
                            firstError = transformErrors.px,
                            secondError = transformErrors.py,
                            thirdError = transformErrors.pz,
                            stepOptions = POSITION_SIZE_STEPS,
                            decimals = 3,
                            stepTagPrefix = "build_pos",
                        )
                        TransformSectionHeader(
                            title = stringResource(R.string.world_build_studio_size_section),
                            copyContentDescription = stringResource(R.string.world_build_studio_copy_size_cd),
                            pasteContentDescription = stringResource(R.string.world_build_studio_paste_size_cd),
                            pasteEnabled = transformClipboard.size != null,
                            copyTag = "build_copy_size",
                            pasteTag = "build_paste_size",
                            onCopy = {
                                val parsedSx = LocaleFormatters.parseDecimalFloat(sx)
                                val parsedSy = LocaleFormatters.parseDecimalFloat(sy)
                                val parsedSz = LocaleFormatters.parseDecimalFloat(sz)
                                transformErrors = transformErrors.copy(
                                    sx = if (parsedSx == null) invalidNumberMsg else null,
                                    sy = if (parsedSy == null) invalidNumberMsg else null,
                                    sz = if (parsedSz == null) invalidNumberMsg else null,
                                )
                                if (parsedSx == null || parsedSy == null || parsedSz == null) {
                                    setStatus(fixInvalidNumbersStatus, isError = true)
                                } else {
                                    host.buildTransformClipboard.value =
                                        host.buildTransformClipboard.value.copy(
                                            size = Vec3(parsedSx, parsedSy, parsedSz),
                                        )
                                    setStatus(copiedSizeStatus)
                                }
                            },
                            onPaste = {
                                val copied = transformClipboard.size ?: return@TransformSectionHeader
                                sx = LocaleFormatters.formatDecimal(copied.x, decimals = 3)
                                sy = LocaleFormatters.formatDecimal(copied.y, decimals = 3)
                                sz = LocaleFormatters.formatDecimal(copied.z, decimals = 3)
                                transformErrors = transformErrors.copy(sx = null, sy = null, sz = null)
                                setStatus(pastedSizeStatus)
                            },
                        )
                        ResponsiveAxisTripleRow(
                            firstValue = sx,
                            onFirstChange = {
                                sx = it
                                if (transformErrors.sx != null) transformErrors = transformErrors.copy(sx = null)
                            },
                            firstLabel = stringResource(R.string.world_build_studio_size_x),
                            secondValue = sy,
                            onSecondChange = {
                                sy = it
                                if (transformErrors.sy != null) transformErrors = transformErrors.copy(sy = null)
                            },
                            secondLabel = stringResource(R.string.world_build_studio_size_y),
                            thirdValue = sz,
                            onThirdChange = {
                                sz = it
                                if (transformErrors.sz != null) transformErrors = transformErrors.copy(sz = null)
                            },
                            thirdLabel = stringResource(R.string.world_build_studio_size_z),
                            host = host,
                            firstTag = "build_size_x",
                            secondTag = "build_size_y",
                            thirdTag = "build_size_z",
                            firstError = transformErrors.sx,
                            secondError = transformErrors.sy,
                            thirdError = transformErrors.sz,
                            stepOptions = POSITION_SIZE_STEPS,
                            decimals = 3,
                            valueRange = 0.01f..64f,
                            stepTagPrefix = "build_size",
                        )
                        TransformSectionHeader(
                            title = stringResource(R.string.world_build_studio_rotation_section),
                            copyContentDescription = stringResource(R.string.world_build_studio_copy_rotation_cd),
                            pasteContentDescription = stringResource(R.string.world_build_studio_paste_rotation_cd),
                            pasteEnabled = transformClipboard.rotationDegrees != null,
                            copyTag = "build_copy_rot",
                            pasteTag = "build_paste_rot",
                            onCopy = {
                                val parsedRx = LocaleFormatters.parseDecimalFloat(rx)
                                val parsedRy = LocaleFormatters.parseDecimalFloat(ry)
                                val parsedRz = LocaleFormatters.parseDecimalFloat(rz)
                                transformErrors = transformErrors.copy(
                                    rx = if (parsedRx == null) invalidNumberMsg else null,
                                    ry = if (parsedRy == null) invalidNumberMsg else null,
                                    rz = if (parsedRz == null) invalidNumberMsg else null,
                                )
                                if (parsedRx == null || parsedRy == null || parsedRz == null) {
                                    setStatus(fixInvalidNumbersStatus, isError = true)
                                } else {
                                    host.buildTransformClipboard.value =
                                        host.buildTransformClipboard.value.copy(
                                            rotationDegrees = Vec3(parsedRx, parsedRy, parsedRz),
                                        )
                                    setStatus(copiedRotStatus)
                                }
                            },
                            onPaste = {
                                val copied = transformClipboard.rotationDegrees ?: return@TransformSectionHeader
                                rx = LocaleFormatters.formatDecimal(copied.x, decimals = 1)
                                ry = LocaleFormatters.formatDecimal(copied.y, decimals = 1)
                                rz = LocaleFormatters.formatDecimal(copied.z, decimals = 1)
                                transformErrors = transformErrors.copy(rx = null, ry = null, rz = null)
                                setStatus(pastedRotStatus)
                            },
                        )
                        ResponsiveAxisTripleRow(
                            firstValue = rx,
                            onFirstChange = {
                                rx = it
                                if (transformErrors.rx != null) transformErrors = transformErrors.copy(rx = null)
                            },
                            firstLabel = stringResource(R.string.world_build_studio_rot_x),
                            secondValue = ry,
                            onSecondChange = {
                                ry = it
                                if (transformErrors.ry != null) transformErrors = transformErrors.copy(ry = null)
                            },
                            secondLabel = stringResource(R.string.world_build_studio_rot_y),
                            thirdValue = rz,
                            onThirdChange = {
                                rz = it
                                if (transformErrors.rz != null) transformErrors = transformErrors.copy(rz = null)
                            },
                            thirdLabel = stringResource(R.string.world_build_studio_rot_z),
                            host = host,
                            firstTag = "build_rot_x",
                            secondTag = "build_rot_y",
                            thirdTag = "build_rot_z",
                            firstError = transformErrors.rx,
                            secondError = transformErrors.ry,
                            thirdError = transformErrors.rz,
                            stepOptions = ROTATION_STEPS,
                            decimals = 1,
                            stepTagPrefix = "build_rot",
                        )
                        ThemedButton(
                            enabled = isConnected,
                            onClick = {
                                val parsedPx = LocaleFormatters.parseDecimalFloat(px)
                                val parsedPy = LocaleFormatters.parseDecimalFloat(py)
                                val parsedPz = LocaleFormatters.parseDecimalFloat(pz)
                                val parsedSx = LocaleFormatters.parseDecimalFloat(sx)
                                val parsedSy = LocaleFormatters.parseDecimalFloat(sy)
                                val parsedSz = LocaleFormatters.parseDecimalFloat(sz)
                                val parsedRx = LocaleFormatters.parseDecimalFloat(rx)
                                val parsedRy = LocaleFormatters.parseDecimalFloat(ry)
                                val parsedRz = LocaleFormatters.parseDecimalFloat(rz)

                                transformErrors = BuildTransformErrors(
                                    px = if (parsedPx == null) invalidNumberMsg else null,
                                    py = if (parsedPy == null) invalidNumberMsg else null,
                                    pz = if (parsedPz == null) invalidNumberMsg else null,
                                    sx = if (parsedSx == null) invalidNumberMsg else null,
                                    sy = if (parsedSy == null) invalidNumberMsg else null,
                                    sz = if (parsedSz == null) invalidNumberMsg else null,
                                    rx = if (parsedRx == null) invalidNumberMsg else null,
                                    ry = if (parsedRy == null) invalidNumberMsg else null,
                                    rz = if (parsedRz == null) invalidNumberMsg else null,
                                )

                                if (parsedPx == null || parsedPy == null || parsedPz == null ||
                                    parsedSx == null || parsedSy == null || parsedSz == null ||
                                    parsedRx == null || parsedRy == null || parsedRz == null
                                ) {
                                    setStatus(fixInvalidNumbersStatus, isError = true)
                                    return@ThemedButton
                                }

                                val targetPos = Vec3(parsedPx, parsedPy, parsedPz)
                                val targetEuler = Vec3(parsedRx, parsedRy, parsedRz)
                                val targetScale = Vec3(
                                    parsedSx.coerceIn(0.01f, 64f),
                                    parsedSy.coerceIn(0.01f, 64f),
                                    parsedSz.coerceIn(0.01f, 64f),
                                )
                                val targetRot =
                                    Quat
                                        .fromEulerDegrees(
                                            xDeg = targetEuler.x,
                                            yDeg = targetEuler.y,
                                            zDeg = targetEuler.z,
                                        ).toPackedXyz()
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.editObjectTransform(
                                            selectedObject.localId,
                                            position = targetPos,
                                            rotationXyz = targetRot,
                                            scale = targetScale,
                                        )
                                    }
                                ) {
                                    val base = lastAppliedSnapshot ?: BuildObjectSnapshot(
                                        position = selectedObject.position,
                                        rotationEulerDeg = initialEuler,
                                        scale = selectedObject.scale,
                                        params = shapeParams,
                                        kind = BuildEditKind.TRANSFORM,
                                    )
                                    val preSnapshot = base.copy(kind = BuildEditKind.TRANSFORM)
                                    val postSnapshot = base.copy(
                                        position = targetPos,
                                        rotationEulerDeg = targetEuler,
                                        scale = targetScale,
                                        kind = BuildEditKind.TRANSFORM,
                                    )
                                    activeHistory?.recordTransition(preSnapshot, postSnapshot)
                                    lastAppliedSnapshot = postSnapshot
                                    historyRevision += 1
                                    setStatus("Applied transform & rotation")
                                }
                            },
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .defaultMinSize(
                                    minHeight = 48.dp,
                                ).testTag("build_apply_transform"),
                        ) { Text(stringResource(R.string.world_build_studio_apply_transform)) }

                        // Quick Permissions (Next Owner) matching approved Stitch mockup
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        val ownerMask = inspectInfo?.ownerMask ?: ObjectPermissionsLogic.PERM_ALL
                        val curNextMask =
                            inspectInfo?.nextOwnerMask
                                ?: (ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_MOVE)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedSectionTitle(stringResource(R.string.world_build_studio_quick_permissions))
                            Text(
                                text = stringResource(R.string.world_build_studio_perms_next_owner),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        val quickToggle: (Long) -> Unit = { bit ->
                            val toggled =
                                if ((curNextMask and bit) !=
                                    0L
                                ) {
                                    (curNextMask and bit.inv())
                                } else {
                                    (curNextMask or bit)
                                }
                            val sanitized =
                                ObjectPermissionsLogic.sanitizeNextOwnerMask(
                                    ownerMask = ownerMask,
                                    desiredNextOwnerMask = toggled,
                                    toggledBit = bit,
                                )
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { setStatus(it, isError = true) },
                                ) {
                                    session.setObjectPermissionMask(
                                        localId = selectedObject.localId,
                                        field = ObjectPermissionsLogic.FIELD_NEXT_OWNER,
                                        newMask = sanitized,
                                        previousMask = curNextMask,
                                    )
                                }
                            ) {
                                setStatus("Updated Next Owner permissions")
                            }
                        }
                        val effectiveOwner = if (ownerMask == 0L) ObjectPermissionsLogic.PERM_ALL else ownerMask
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemedChip(
                                selected = (curNextMask and ObjectPermissionsLogic.PERM_MODIFY) != 0L,
                                enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_MODIFY) != 0L,
                                onClick = { quickToggle(ObjectPermissionsLogic.PERM_MODIFY) },
                                label = { Text(stringResource(R.string.world_build_studio_perm_modify)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_quick_perm_mod"),
                            )
                            ThemedChip(
                                selected = (curNextMask and ObjectPermissionsLogic.PERM_COPY) != 0L,
                                enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L,
                                onClick = { quickToggle(ObjectPermissionsLogic.PERM_COPY) },
                                label = { Text(stringResource(R.string.world_build_studio_perm_copy)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_quick_perm_copy"),
                            )
                            ThemedChip(
                                selected = (curNextMask and ObjectPermissionsLogic.PERM_TRANSFER) != 0L,
                                enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_TRANSFER) != 0L,
                                onClick = { quickToggle(ObjectPermissionsLogic.PERM_TRANSFER) },
                                label = { Text(stringResource(R.string.world_build_studio_perm_transfer)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_quick_perm_trans"),
                            )
                            ThemedButton(
                                onClick = {
                                    host.subViews.select(
                                        app.linkpoint.viewer.ScreenSubViewRegistry.SCREEN_BUILD,
                                        BuildStudioTab.PERMISSIONS.name.lowercase(),
                                    )
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_open_full_perms"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.world_build_studio_open_full_perms))
                            }
                        }

                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        ThemedSectionTitle("Prim Flags")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FlagToggle("Physical", physics, enabled = isConnected) { next ->
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.updateObjectFlags(
                                            selectedObject.localId,
                                            next,
                                            temporary,
                                            phantom,
                                            castShadows,
                                        )
                                    }
                                ) {
                                    physics = next
                                }
                            }
                            FlagToggle("Phantom", phantom, enabled = isConnected) { next ->
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.updateObjectFlags(
                                            selectedObject.localId,
                                            physics,
                                            temporary,
                                            next,
                                            castShadows,
                                        )
                                    }
                                ) {
                                    phantom = next
                                }
                            }
                            FlagToggle("Temporary", temporary, enabled = isConnected) { next ->
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.updateObjectFlags(
                                            selectedObject.localId,
                                            physics,
                                            next,
                                            phantom,
                                            castShadows,
                                        )
                                    }
                                ) {
                                    temporary = next
                                }
                            }
                            FlagToggle("Shadows", castShadows, enabled = isConnected) { next ->
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.updateObjectFlags(
                                            selectedObject.localId,
                                            physics,
                                            temporary,
                                            phantom,
                                            next,
                                        )
                                    }
                                ) {
                                    castShadows = next
                                }
                            }
                        }

                        ThemedSectionTitle("For Sale")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                0 to "Not for sale",
                                1 to "Original",
                                2 to "Copy",
                                3 to "Contents",
                            ).forEach { (code, lbl) ->
                                ThemedChip(
                                    selected = saleType == code,
                                    onClick = { saleType = code },
                                    label = { Text(lbl) },
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedTextField(
                                value = salePrice,
                                onValueChange = { salePrice = it.filter(Char::isDigit).take(7) },
                                label = { Text(stringResource(R.string.world_build_studio_price_l)) },
                                enabled = saleType > 0,
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f).worldTextInputFocus(host.worldInput),
                            )
                            ThemedButton(
                                enabled = isConnected,
                                onClick = {
                                    if (runConnectedSessionAction(
                                            session = session,
                                            disconnectedMessage = disconnectedMsg,
                                            onDisconnected = { setStatus(it, isError = true) },
                                        ) {
                                            session.updateObjectSale(
                                                selectedObject.localId,
                                                saleType,
                                                salePrice.toIntOrNull() ?: 0,
                                            )
                                        }
                                    ) {
                                        setStatus("Updated sale settings")
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_save_sale"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) { Text(stringResource(R.string.world_build_studio_set_sale)) }
                        }
                    }
                }

                BuildStudioTab.PERMISSIONS -> {
                    if (selectedObject != null) {
                        val ownerMask = inspectInfo?.ownerMask ?: ObjectPermissionsLogic.PERM_ALL
                        val effectiveOwner = if (ownerMask == 0L) ObjectPermissionsLogic.PERM_ALL else ownerMask
                        val groupMask = inspectInfo?.groupMask ?: 0L
                        val everyoneMask = inspectInfo?.everyoneMask ?: 0L
                        val nextOwnerMask =
                            inspectInfo?.nextOwnerMask
                                ?: (ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_MOVE)

                        val shareWithGroup =
                            (groupMask and ObjectPermissionsLogic.PERM_MOVE) != 0L ||
                                (groupMask and ObjectPermissionsLogic.PERM_MODIFY) != 0L ||
                                (groupMask and ObjectPermissionsLogic.PERM_COPY) != 0L
                        val everyoneCopy = (everyoneMask and ObjectPermissionsLogic.PERM_COPY) != 0L
                        val everyoneMove = (everyoneMask and ObjectPermissionsLogic.PERM_MOVE) != 0L
                        val nextMod = (nextOwnerMask and ObjectPermissionsLogic.PERM_MODIFY) != 0L
                        val nextCopy = (nextOwnerMask and ObjectPermissionsLogic.PERM_COPY) != 0L
                        val nextTrans = (nextOwnerMask and ObjectPermissionsLogic.PERM_TRANSFER) != 0L

                        val ownerSummary =
                            buildList {
                                if ((effectiveOwner and ObjectPermissionsLogic.PERM_MODIFY) != 0L) add("Modify")
                                if ((effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L) add("Copy")
                                if ((effectiveOwner and ObjectPermissionsLogic.PERM_TRANSFER) != 0L) add("Transfer")
                            }.ifEmpty { listOf("None") }.joinToString(" · ")

                        ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_owner_summary))
                        Text(ownerSummary, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)

                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_group))
                        PermissionSwitchRow(
                            label = stringResource(R.string.world_build_studio_perms_share_group),
                            checked = shareWithGroup,
                            enabled = isConnected,
                            testTag = "build_perm_group_share",
                        ) { enabled ->
                            val nextGroupMask = ObjectPermissionsLogic.sanitizeGroupMask(ownerMask, enabled)
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { setStatus(it, isError = true) },
                                ) {
                                    session.setObjectPermissionMask(
                                        localId = selectedObject.localId,
                                        field = ObjectPermissionsLogic.FIELD_GROUP,
                                        newMask = nextGroupMask,
                                        previousMask = groupMask,
                                    )
                                }
                            ) {
                                setStatus("Updated Group permissions")
                            }
                        }

                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_everyone))
                        PermissionSwitchRow(
                            label = stringResource(R.string.world_build_studio_perms_everyone_copy),
                            checked = everyoneCopy,
                            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L,
                            testTag = "build_perm_everyone_copy",
                        ) { allowCopy ->
                            val nextEveryone =
                                ObjectPermissionsLogic.sanitizeEveryoneMask(
                                    ownerMask,
                                    allowCopy,
                                    everyoneMove,
                                )
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { setStatus(it, isError = true) },
                                ) {
                                    session.setObjectPermissionMask(
                                        localId = selectedObject.localId,
                                        field = ObjectPermissionsLogic.FIELD_EVERYONE,
                                        newMask = nextEveryone,
                                        previousMask = everyoneMask,
                                    )
                                }
                            ) {
                                setStatus("Updated Everyone permissions")
                            }
                        }
                        PermissionSwitchRow(
                            label = stringResource(R.string.world_build_studio_perms_everyone_move),
                            checked = everyoneMove,
                            enabled = isConnected,
                            testTag = "build_perm_everyone_move",
                        ) { allowMove ->
                            val nextEveryone =
                                ObjectPermissionsLogic.sanitizeEveryoneMask(
                                    ownerMask,
                                    everyoneCopy,
                                    allowMove,
                                )
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { setStatus(it, isError = true) },
                                ) {
                                    session.setObjectPermissionMask(
                                        localId = selectedObject.localId,
                                        field = ObjectPermissionsLogic.FIELD_EVERYONE,
                                        newMask = nextEveryone,
                                        previousMask = everyoneMask,
                                    )
                                }
                            ) {
                                setStatus("Updated Everyone permissions")
                            }
                        }

                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                        ThemedSectionTitle(stringResource(R.string.world_build_studio_perms_next_owner))
                        val updateNextOwner: (Long, Boolean) -> Unit = { bit, checked ->
                            val desired = if (checked) (nextOwnerMask or bit) else (nextOwnerMask and bit.inv())
                            val sanitized =
                                ObjectPermissionsLogic.sanitizeNextOwnerMask(
                                    ownerMask = ownerMask,
                                    desiredNextOwnerMask = desired,
                                    toggledBit = bit,
                                )
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { setStatus(it, isError = true) },
                                ) {
                                    session.setObjectPermissionMask(
                                        localId = selectedObject.localId,
                                        field = ObjectPermissionsLogic.FIELD_NEXT_OWNER,
                                        newMask = sanitized,
                                        previousMask = nextOwnerMask,
                                    )
                                }
                            ) {
                                setStatus("Updated Next Owner permissions")
                            }
                        }
                        PermissionSwitchRow(
                            label = stringResource(R.string.world_build_studio_perm_modify),
                            checked = nextMod,
                            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_MODIFY) != 0L,
                            testTag = "build_perm_next_modify",
                        ) { updateNextOwner(ObjectPermissionsLogic.PERM_MODIFY, it) }
                        PermissionSwitchRow(
                            label = stringResource(R.string.world_build_studio_perm_copy),
                            checked = nextCopy,
                            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_COPY) != 0L,
                            testTag = "build_perm_next_copy",
                        ) { updateNextOwner(ObjectPermissionsLogic.PERM_COPY, it) }
                        PermissionSwitchRow(
                            label = stringResource(R.string.world_build_studio_perm_transfer),
                            checked = nextTrans,
                            enabled = isConnected && (effectiveOwner and ObjectPermissionsLogic.PERM_TRANSFER) != 0L,
                            testTag = "build_perm_next_transfer",
                        ) { updateNextOwner(ObjectPermissionsLogic.PERM_TRANSFER, it) }
                        Text(
                            text = stringResource(R.string.world_build_studio_perms_rule_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }

                BuildStudioTab.SHAPE -> {
                    if (selectedObject != null) {
                        ThemedSectionTitle("Prim Type Preset")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (preset in PrimPreset.entries) {
                                ThemedChip(
                                    selected =
                                    shapeParams.pathCurve == preset.pathCurve &&
                                        (shapeParams.profileCurve and 0x0F) == preset.profileCurve,
                                    enabled = isConnected,
                                    onClick = {
                                        val nextParams =
                                            shapeParams.copy(
                                                pathCurve = preset.pathCurve,
                                                profileCurve = preset.profileCurve,
                                                pathScaleX = (200 - preset.pathScaleX) * 0.01f,
                                                pathScaleY = (200 - preset.pathScaleY) * 0.01f,
                                            )
                                        if (runConnectedSessionAction(
                                                session = session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { setStatus(it, isError = true) },
                                            ) {
                                                session.updateObjectShape(selectedObject.localId, nextParams)
                                            }
                                        ) {
                                            val base = lastAppliedSnapshot ?: BuildObjectSnapshot(
                                                position = selectedObject.position,
                                                rotationEulerDeg = initialEuler,
                                                scale = selectedObject.scale,
                                                params = shapeParams,
                                                kind = BuildEditKind.SHAPE,
                                            )
                                            val preSnapshot = base.copy(kind = BuildEditKind.SHAPE)
                                            val postSnapshot = base.copy(
                                                params = nextParams,
                                                kind = BuildEditKind.SHAPE,
                                            )
                                            activeHistory?.recordTransition(preSnapshot, postSnapshot)
                                            lastAppliedSnapshot = postSnapshot
                                            historyRevision += 1
                                            shapeParams = nextParams
                                            setStatus("Changed shape to ${preset.label}")
                                        }
                                    },
                                    label = { Text(preset.label) },
                                )
                            }
                        }
                        ShapeSlider("Hollow", shapeParams.profileHollow, 0f..0.95f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(profileHollow = it)
                        }
                        ShapeSlider("Path Cut Begin", shapeParams.pathBegin, 0f..0.95f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(pathBegin = minOf(it, shapeParams.pathEnd - 0.02f))
                        }
                        ShapeSlider("Path Cut End", shapeParams.pathEnd, 0.05f..1f, defaultValue = 1f, host = host) {
                            shapeParams = shapeParams.copy(pathEnd = maxOf(it, shapeParams.pathBegin + 0.02f))
                        }
                        ShapeSlider("Profile Cut Begin", shapeParams.profileBegin, 0f..0.95f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(profileBegin = minOf(it, shapeParams.profileEnd - 0.02f))
                        }
                        ShapeSlider("Profile Cut End", shapeParams.profileEnd, 0.05f..1f, defaultValue = 1f, host = host) {
                            shapeParams = shapeParams.copy(profileEnd = maxOf(it, shapeParams.profileBegin + 0.02f))
                        }
                        ShapeSlider("Twist", shapeParams.twist, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(twist = it)
                        }
                        ShapeSlider("Twist Begin", shapeParams.twistBegin, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(twistBegin = it)
                        }
                        ShapeSlider("Taper X", shapeParams.taperX, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(taperX = it)
                        }
                        ShapeSlider("Taper Y", shapeParams.taperY, -1f..1f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(taperY = it)
                        }
                        ShapeSlider("Top Shear X", shapeParams.shearX, -0.5f..0.5f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(shearX = it)
                        }
                        ShapeSlider("Top Shear Y", shapeParams.shearY, -0.5f..0.5f, defaultValue = 0f, host = host) {
                            shapeParams = shapeParams.copy(shearY = it)
                        }
                        ThemedButton(
                            enabled = isConnected,
                            onClick = {
                                if (runConnectedSessionAction(
                                        session = session,
                                        disconnectedMessage = disconnectedMsg,
                                        onDisconnected = { setStatus(it, isError = true) },
                                    ) {
                                        session.updateObjectShape(selectedObject.localId, shapeParams)
                                    }
                                ) {
                                    val base = lastAppliedSnapshot ?: BuildObjectSnapshot(
                                        position = selectedObject.position,
                                        rotationEulerDeg = initialEuler,
                                        scale = selectedObject.scale,
                                        params = selectedObject.params,
                                        kind = BuildEditKind.SHAPE,
                                    )
                                    val preSnapshot = base.copy(kind = BuildEditKind.SHAPE)
                                    val postSnapshot = base.copy(
                                        params = shapeParams,
                                        kind = BuildEditKind.SHAPE,
                                    )
                                    activeHistory?.recordTransition(preSnapshot, postSnapshot)
                                    lastAppliedSnapshot = postSnapshot
                                    historyRevision += 1
                                    setStatus("Sent shape update")
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_apply_shape"),
                        ) { Text(stringResource(R.string.world_build_studio_apply_shape_parameters)) }
                    }
                }

                BuildStudioTab.TEXTURE -> {
                    if (selectedObject != null) {
                        var sceneVersion by remember(
                            selectedObject.localId,
                        ) { mutableLongStateOf(session.scene.version) }
                        LaunchedEffect(selectedObject.localId, activeTab) {
                            while (activeTab == BuildStudioTab.TEXTURE) {
                                val currentVersion = session.scene.version
                                if (currentVersion != sceneVersion) {
                                    sceneVersion = currentVersion
                                }
                                delay(250L)
                            }
                        }
                        val liveObject =
                            remember(selectedObject, sceneVersion) {
                                session.scene.get(selectedObject.localId) ?: selectedObject
                            }
                        val faceCount =
                            remember(
                                liveObject.localId,
                                liveObject.params,
                                liveObject.sculpt,
                                liveObject.materialIds,
                                liveObject.textures,
                                sceneVersion,
                            ) {
                                val meshFaces =
                                    liveObject.sculpt
                                        ?.takeIf { it.kind == SculptKind.MESH }
                                        ?.let {
                                            host.meshes
                                                .peek(it.assetId)
                                                ?.faces
                                                ?.size
                                        }
                                liveObject.resolvedFaceCount(meshFaces)
                            }
                        val te =
                            liveObject.textures ?: TextureEntry(
                                FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                                emptyMap(),
                            )
                        var faceIdx by remember(
                            liveObject.localId,
                            initialFaceIndex,
                        ) { mutableIntStateOf(initialFaceIndex) }
                        LaunchedEffect(liveObject.localId, faceCount) {
                            if (faceIdx >= faceCount) {
                                faceIdx = -1
                            }
                        }
                        var textureMode by remember(liveObject.localId) { mutableStateOf(TextureEditMode.LEGACY) }
                        val curFace =
                            remember(liveObject.localId, faceIdx, te) {
                                if (faceIdx < 0) te.default else te.face(faceIdx)
                            }
                        var texUuidStr by remember(
                            faceIdx,
                            liveObject.localId,
                        ) { mutableStateOf(curFace.textureId.toString()) }
                        var pickedLegacyTexName by remember(
                            faceIdx,
                            liveObject.localId,
                        ) { mutableStateOf<String?>(null) }
                        var showLegacyManualUuid by remember(faceIdx, liveObject.localId) { mutableStateOf(false) }
                        var legacyTexUuidError by remember(
                            faceIdx,
                            liveObject.localId,
                        ) { mutableStateOf<String?>(null) }
                        var repU by remember(
                            faceIdx,
                            liveObject.localId,
                        ) { mutableStateOf(LocaleFormatters.formatDecimal(curFace.repeatU, decimals = 2)) }
                        var repV by remember(
                            faceIdx,
                            liveObject.localId,
                        ) { mutableStateOf(LocaleFormatters.formatDecimal(curFace.repeatV, decimals = 2)) }
                        var repUError by remember(faceIdx, liveObject.localId) { mutableStateOf<String?>(null) }
                        var repVError by remember(faceIdx, liveObject.localId) { mutableStateOf<String?>(null) }
                        var offU by remember(faceIdx, liveObject.localId) { mutableFloatStateOf(curFace.offsetU) }
                        var offV by remember(faceIdx, liveObject.localId) { mutableFloatStateOf(curFace.offsetV) }
                        var rotationDeg by remember(faceIdx, liveObject.localId, curFace.rotation) {
                            mutableFloatStateOf(BuildStudioTextureLogic.radiansToNormalizedDegrees(curFace.rotation))
                        }
                        var glow by remember(faceIdx, liveObject.localId) { mutableFloatStateOf(curFace.glow) }
                        var fullbright by remember(faceIdx, liveObject.localId) { mutableStateOf(curFace.fullbright) }
                        var tintR by remember(faceIdx, liveObject.localId) {
                            mutableFloatStateOf(curFace.color.getOrNull(0) ?: 1f)
                        }
                        var tintG by remember(faceIdx, liveObject.localId) {
                            mutableFloatStateOf(curFace.color.getOrNull(1) ?: 1f)
                        }
                        var tintB by remember(faceIdx, liveObject.localId) {
                            mutableFloatStateOf(curFace.color.getOrNull(2) ?: 1f)
                        }
                        var alpha by remember(faceIdx, liveObject.localId) {
                            mutableFloatStateOf(curFace.color.getOrNull(3) ?: 1f)
                        }

                        val pickTextureTitle = stringResource(R.string.world_build_studio_picker_title_texture)
                        val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)
                        val invalidNumberMsg = stringResource(R.string.world_build_studio_invalid_number_error)
                        val fixInvalidNumbersStatus =
                            stringResource(R.string.world_build_studio_fix_invalid_numbers_status)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedSectionTitle("Target Face")
                            Text(
                                text =
                                if (faceIdx < 0) {
                                    stringResource(R.string.world_build_studio_all_faces_count, faceCount)
                                } else {
                                    stringResource(R.string.world_build_studio_face_selected, faceIdx)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.primary,
                                modifier = Modifier.testTag("build_target_face_summary"),
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemedChip(
                                selected = faceIdx < 0,
                                onClick = { faceIdx = -1 },
                                label = { Text(stringResource(R.string.world_build_studio_all_faces)) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("build_face_all"),
                            )
                            for (f in 0 until faceCount) {
                                ThemedChip(
                                    selected = faceIdx == f,
                                    onClick = { faceIdx = f },
                                    label = { Text(stringResource(R.string.world_build_studio_f, f)) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minWidth = 48.dp,
                                            minHeight = 48.dp,
                                        ).testTag("build_face_$f"),
                                )
                            }
                        }

                        TextureModeToggle(
                            mode = textureMode,
                            onModeChange = { textureMode = it },
                        )

                        when (textureMode) {
                            TextureEditMode.LEGACY -> {
                                val resolvedLegacyName =
                                    remember(inventoryState, texUuidStr, pickedLegacyTexName) {
                                        pickedLegacyTexName
                                            ?: BuildStudioTextureLogic.resolveAssetDisplayName(
                                                inventoryState,
                                                BuildStudioTextureLogic.parseRequiredUuid(texUuidStr),
                                            )
                                    }
                                Surface(
                                    color = cs.surfaceContainerHigh,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("build_legacy_texture_card"),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Image,
                                                contentDescription = null,
                                                tint = cs.primary,
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text =
                                                    resolvedLegacyName
                                                        ?: if (texUuidStr.isBlank()) {
                                                            stringResource(
                                                                R.string.world_build_studio_no_asset_selected,
                                                            )
                                                        } else {
                                                            stringResource(R.string.world_build_studio_custom_uuid)
                                                        },
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = cs.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.testTag("build_legacy_tex_name"),
                                                )
                                                ThemedButton(
                                                    onClick = { showLegacyManualUuid = !showLegacyManualUuid },
                                                    variant = ThemedButtonVariant.TEXT,
                                                    modifier =
                                                    Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .testTag("build_legacy_manual_uuid_toggle"),
                                                ) {
                                                    Text(
                                                        stringResource(
                                                            if (showLegacyManualUuid) {
                                                                R.string.world_build_studio_hide_uuid
                                                            } else {
                                                                R.string.world_build_studio_manual_uuid
                                                            },
                                                        ),
                                                    )
                                                }
                                            }
                                            ThemedButton(
                                                onClick = {
                                                    activeAssetPicker =
                                                        AssetPickerRequest(
                                                            assetType = InventoryActionLogic.ASSET_TEXTURE,
                                                            title = pickTextureTitle,
                                                            onPicked = { assetId, itemName ->
                                                                texUuidStr = assetId.toString()
                                                                pickedLegacyTexName = itemName
                                                                legacyTexUuidError = null
                                                            },
                                                        )
                                                },
                                                variant = ThemedButtonVariant.OUTLINED,
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("build_legacy_tex_browse"),
                                            ) {
                                                Text(stringResource(R.string.world_build_studio_browse))
                                            }
                                        }

                                        if (showLegacyManualUuid || legacyTexUuidError != null) {
                                            ThemedTextField(
                                                value = texUuidStr,
                                                onValueChange = {
                                                    texUuidStr = it.trim()
                                                    pickedLegacyTexName = null
                                                    legacyTexUuidError = null
                                                },
                                                label = {
                                                    Text(
                                                        stringResource(R.string.world_build_studio_texture_uuid),
                                                    )
                                                },
                                                isError = legacyTexUuidError != null,
                                                errorMessage = legacyTexUuidError,
                                                singleLine = true,
                                                modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .worldTextInputFocus(host.worldInput)
                                                    .testTag("build_legacy_tex_uuid"),
                                            )
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ThemedTextField(
                                        repU,
                                        {
                                            repU = it
                                            repUError = null
                                        },
                                        label = {
                                            Text(stringResource(R.string.world_build_studio_repeat_u))
                                        },
                                        isError = repUError != null,
                                        errorMessage = repUError,
                                        singleLine = true,
                                        keyboardOptions =
                                        KeyboardOptions(
                                            keyboardType = KeyboardType.Decimal,
                                        ),
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("build_repeat_u"),
                                    )
                                    ThemedTextField(
                                        repV,
                                        {
                                            repV = it
                                            repVError = null
                                        },
                                        label = {
                                            Text(stringResource(R.string.world_build_studio_repeat_v))
                                        },
                                        isError = repVError != null,
                                        errorMessage = repVError,
                                        singleLine = true,
                                        keyboardOptions =
                                        KeyboardOptions(
                                            keyboardType = KeyboardType.Decimal,
                                        ),
                                        modifier =
                                        Modifier
                                            .weight(1f)
                                            .worldTextInputFocus(host.worldInput)
                                            .testTag("build_repeat_v"),
                                    )
                                    ThemedButton(
                                        onClick = {
                                            texUuidStr = FaceAppearance.BLANK_ID.toString()
                                            pickedLegacyTexName = "Blank Texture"
                                            legacyTexUuidError = null
                                        },
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) { Text(stringResource(R.string.world_build_studio_blank)) }
                                }
                                ShapeSlider("Offset U", offU, -1f..1f) { offU = it }
                                ShapeSlider("Offset V", offV, -1f..1f) { offV = it }
                                ThemedLabeledSlider(
                                    label = stringResource(R.string.world_build_studio_rotation),
                                    value = rotationDeg.coerceIn(-180f, 180f),
                                    onValueChange = { rotationDeg = it },
                                    valueRange = -180f..180f,
                                    unit = SliderValueUnit.DEGREES,
                                    modifier = Modifier.testTag("build_legacy_rotation"),
                                )
                                ShapeSlider("Glow", glow, 0f..1f) { glow = it }
                                ShapeSlider("Red", tintR, 0f..1f) { tintR = it }
                                ShapeSlider("Green", tintG, 0f..1f) { tintG = it }
                                ShapeSlider("Blue", tintB, 0f..1f) { tintB = it }
                                ShapeSlider("Opacity", alpha, 0f..1f) { alpha = it }
                                FlagToggle("Fullbright", fullbright) { fullbright = it }
                                ThemedButton(
                                    enabled = isConnected,
                                    onClick = {
                                        val parsedTex = BuildStudioTextureLogic.parseRequiredUuid(texUuidStr)
                                        val parsedRepU = LocaleFormatters.parseDecimalFloat(repU)
                                        val parsedRepV = LocaleFormatters.parseDecimalFloat(repV)
                                        repUError = if (parsedRepU == null) invalidNumberMsg else null
                                        repVError = if (parsedRepV == null) invalidNumberMsg else null
                                        if (parsedTex == null) {
                                            legacyTexUuidError = invalidUuidMsg
                                            showLegacyManualUuid = true
                                            setStatus("Invalid Texture UUID. $invalidUuidMsg", isError = true)
                                            return@ThemedButton
                                        }
                                        legacyTexUuidError = null
                                        if (parsedRepU == null || parsedRepV == null) {
                                            setStatus(fixInvalidNumbersStatus, isError = true)
                                            return@ThemedButton
                                        }
                                        val updatedFace =
                                            curFace.copy(
                                                textureId = parsedTex,
                                                color = floatArrayOf(tintR, tintG, tintB, alpha),
                                                repeatU = parsedRepU,
                                                repeatV = parsedRepV,
                                                glow = glow,
                                                offsetU = offU,
                                                offsetV = offV,
                                                rotation = BuildStudioTextureLogic.degreesToRadians(rotationDeg),
                                                fullbright = fullbright,
                                            )
                                        val updatedTe =
                                            if (faceIdx <
                                                0
                                            ) {
                                                te.copyWithDefault(updatedFace, clearExplicit = true)
                                            } else {
                                                te.withFace(faceIdx, updatedFace)
                                            }
                                        if (runConnectedSessionAction(
                                                session = session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { setStatus(it, isError = true) },
                                            ) {
                                                session.updateObjectTextureEntry(liveObject.localId, updatedTe)
                                            }
                                        ) {
                                            setStatus("Updated texture & appearance", isError = false)
                                        }
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minHeight = 48.dp,
                                        ).testTag("build_apply_texture"),
                                ) { Text(stringResource(R.string.world_build_studio_apply_texture_color)) }
                            }

                            TextureEditMode.PBR -> {
                                BuildStudioPbrSection(
                                    host = host,
                                    liveObject = liveObject,
                                    faceIdx = faceIdx,
                                    faceCount = faceCount,
                                    sceneVersion = sceneVersion,
                                    capabilities = capabilities,
                                    inventoryState = inventoryState,
                                    isConnected = isConnected,
                                    disconnectedMsg = disconnectedMsg,
                                    onOpenAssetPicker = { assetType, title, onPicked ->
                                        activeAssetPicker = AssetPickerRequest(assetType, title, onPicked)
                                    },
                                    onStatus = { msg, isError -> setStatus(msg, isError) },
                                    onSceneVersionRefresh = { sceneVersion = session.scene.version },
                                )
                            }
                        }
                    }
                }

                BuildStudioTab.FEATURES -> {
                    if (selectedObject != null) {
                        BuildStudioFeaturesTab(
                            host = host,
                            selectedObject = selectedObject,
                            inspectInfo = inspectInfo,
                            inventoryState = inventoryState,
                            capabilities = capabilities,
                            isConnected = isConnected,
                            disconnectedMsg = disconnectedMsg,
                            onOpenAssetPicker = { assetType, title, onPicked ->
                                activeAssetPicker = AssetPickerRequest(assetType, title, onPicked)
                            },
                            onStatus = { msg, isError -> setStatus(msg, isError) },
                        )
                    }
                }

                BuildStudioTab.CONTENTS -> {
                    if (selectedObject != null) {
                        BuildStudioContentsTab(
                            host = host,
                            selectedObject = selectedObject,
                            inspectInfo = inspectInfo,
                            items = objId?.let { taskInventories[it] },
                            loadState = objId?.let { taskInventoryStates[it] },
                            scriptStatusMap = scriptStatusMap,
                            isConnected = isConnected,
                            disconnectedMsg = disconnectedMsg,
                            copyingContents = copyingContents,
                            copyWearFeedback = copyWearFeedback,
                            onClearCopyWearError = { localCopyWearError = null },
                            onCopyWearError = { localCopyWearError = it },
                            onShowAddItemDialog = { showAddItemDialog = true },
                            onEditScript = { editingScript = it },
                            onViewNotecard = { readingNotecard = it },
                            onRequestDeleteItem = { pendingDeleteItem = it },
                            onStatus = { msg, isError -> setStatus(msg, isError) },
                        )
                    }
                }
            }
        }

        status?.let { currentStatus ->
            BuildStudioStatusBanner(status = currentStatus)
        }
    }

    if (showDeleteConfirm && selectedObject != null) {
        val objectLabel = inspectInfo?.name?.takeIf { it.isNotBlank() } ?: "Object #${selectedObject.localId}"
        ConfirmDestructiveDialog(
            title = stringResource(R.string.world_confirm_delete_object_title),
            message = stringResource(R.string.world_confirm_delete_object_message, objectLabel),
            confirmLabel = stringResource(R.string.world_confirm_delete_action),
            onConfirm = {
                showDeleteConfirm = false
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { setStatus(it, isError = true) },
                    ) {
                        session.deleteObject(selectedObject.localId)
                    }
                ) {
                    onClose()
                }
            },
            onDismiss = { showDeleteConfirm = false },
            confirmTestTag = "build_delete_confirm",
        )
    }

    val pickerReq = activeAssetPicker
    if (pickerReq != null) {
        InventoryAssetPickerSheet(
            host = host,
            assetType = pickerReq.assetType,
            title = pickerReq.title,
            onSelect = pickerReq.onPicked,
            onDismiss = { activeAssetPicker = null },
        )
    }

    val deleteTarget = pendingDeleteItem
    if (deleteTarget != null && selectedObject != null && objId != null) {
        ThemedDialog(
            title = stringResource(R.string.world_build_studio_remove_from_object_title),
            onDismissRequest = { pendingDeleteItem = null },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingDeleteItem = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.world_build_studio_close))
                }
            },
            confirmButton = {
                ThemedButton(
                    enabled = isConnected,
                    onClick = {
                        if (runConnectedSessionAction(
                                session = session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { setStatus(it, isError = true) },
                            ) {
                                session.removeTaskInventoryItem(selectedObject.localId, objId, deleteTarget.itemId)
                            }
                        ) {
                            setStatus("Removed ${deleteTarget.name}")
                        }
                        pendingDeleteItem = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_delete_confirm"),
                ) {
                    Text(stringResource(R.string.shell_more_remove))
                }
            },
        ) {
            Text(stringResource(R.string.world_build_studio_remove_from_object_body, deleteTarget.name))
        }
    }

    val openScript = editingScript
    if (openScript != null && objId != null) {
        LslScriptEditorDialog(
            host = host,
            objectId = objId,
            scriptItem = openScript,
            canModify = openScript.canModify,
            onDismiss = { editingScript = null },
        )
    }

    val openNotecard = readingNotecard
    if (openNotecard != null && objId != null) {
        NotecardReaderBottomSheet(
            notecardKey = Triple(objId, openNotecard.itemId, notecardReloadNonce),
            title = openNotecard.name,
            loading = notecardLoading,
            error = notecardError,
            body = notecardBody,
            embeddedItems = notecardEmbeddedItems,
            canEdit = false,
            onDismiss = { readingNotecard = null },
            onRetryLoad = { notecardReloadNonce++ },
            onEdit = {},
            onTeleportSlurl = { dest ->
                readingNotecard = null
                host.pendingTeleportPrompt.value = dest
            },
            onCopyItem = { embeddedItem ->
                val _ = session.copyInventoryFromNotecardAsync(
                    notecardItemId = openNotecard.itemId,
                    embeddedItem = embeddedItem,
                    objectId = objId,
                )
            },
        )
    }

    if (showAddItemDialog && selectedObject != null) {
        var filter by remember { mutableStateOf("") }
        val noCopyBadge = stringResource(R.string.world_build_studio_no_copy_badge)
        val candidates =
            remember(inventoryState, filter) {
                filterAddToTaskInventoryCandidates(inventoryState, filter)
            }
        ThemedDialog(
            title = stringResource(R.string.world_build_studio_add_item_title),
            onDismissRequest = { showAddItemDialog = false },
            scrollableBody = false,
            confirmButton = {
                ThemedButton(
                    onClick = { showAddItemDialog = false },
                    variant = ThemedButtonVariant.TEXT,
                ) {
                    Text(stringResource(R.string.world_build_studio_close))
                }
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    label = { Text(stringResource(R.string.world_build_studio_add_item_search)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("contents_add_item_filter"),
                )
                if (candidates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.world_build_studio_add_item_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (invItem in candidates) {
                            val typeLabel = InventoryActionLogic.assetTypeLabel(invItem.assetType)
                            val subtitle = if (invItem.canOwnerCopy) typeLabel else "$typeLabel · $noCopyBadge"
                            Surface(
                                color = cs.surfaceContainerLow,
                                shape = MaterialTheme.shapes.small,
                                modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(enabled = isConnected, role = Role.Button) {
                                        if (!invItem.canOwnerCopy) {
                                            pendingNoCopyAddItem = invItem
                                            showAddItemDialog = false
                                        } else {
                                            if (runConnectedSessionAction(
                                                    session = session,
                                                    disconnectedMessage = disconnectedMsg,
                                                    onDisconnected = { setStatus(it, isError = true) },
                                                ) {
                                                    session.copyInventoryToTask(selectedObject.localId, invItem)
                                                }
                                            ) {
                                                setStatus("Added ${invItem.name}")
                                            }
                                            showAddItemDialog = false
                                        }
                                    },
                            ) {
                                Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text(
                                        invItem.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (invItem.canOwnerCopy) cs.onSurfaceVariant else cs.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val noCopyTarget = pendingNoCopyAddItem
    if (noCopyTarget != null && selectedObject != null) {
        ThemedDialog(
            title = stringResource(R.string.world_build_studio_move_no_copy_title),
            onDismissRequest = { pendingNoCopyAddItem = null },
            dismissButton = {
                ThemedButton(
                    onClick = { pendingNoCopyAddItem = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Text(stringResource(R.string.world_build_studio_close))
                }
            },
            confirmButton = {
                ThemedButton(
                    enabled = isConnected,
                    onClick = {
                        if (runConnectedSessionAction(
                                session = session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { setStatus(it, isError = true) },
                            ) {
                                session.copyInventoryToTask(selectedObject.localId, noCopyTarget)
                            }
                        ) {
                            setStatus("Moved ${noCopyTarget.name}")
                        }
                        pendingNoCopyAddItem = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_move_no_copy_confirm"),
                ) {
                    Text(stringResource(R.string.world_build_studio_move_no_copy_confirm))
                }
            },
        ) {
            Text(stringResource(R.string.world_build_studio_move_no_copy_body, noCopyTarget.name))
        }
    }
}

@Composable
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    ThemedSwitchRow(
        title = label,
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
private fun ResponsiveAxisTripleRow(
    firstValue: String,
    onFirstChange: (String) -> Unit,
    firstLabel: String,
    secondValue: String,
    onSecondChange: (String) -> Unit,
    secondLabel: String,
    thirdValue: String,
    onThirdChange: (String) -> Unit,
    thirdLabel: String,
    host: ViewerHost,
    firstTag: String? = null,
    secondTag: String? = null,
    thirdTag: String? = null,
    firstError: String? = null,
    secondError: String? = null,
    thirdError: String? = null,
    stepOptions: List<AxisStepOption> = POSITION_SIZE_STEPS,
    decimals: Int = 3,
    valueRange: ClosedFloatingPointRange<Float>? = null,
    stepTagPrefix: String? = null,
) {
    val performHaptic = rememberHapticPerformer()
    var selectedStepIndex by remember(stepOptions) { mutableIntStateOf(0) }
    val activeStep = stepOptions.getOrElse(selectedStepIndex) { stepOptions.first() }
    val stepGroupLabel = stringResource(R.string.world_build_axis_step_group_cd)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stepGroupLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            stepOptions.forEachIndexed { index, option ->
                ThemedChip(
                    selected = selectedStepIndex == index,
                    onClick = {
                        selectedStepIndex = index
                        performHaptic(HapticEffect.SELECTION_TICK)
                    },
                    label = { Text(option.label) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .then(
                            if (stepTagPrefix != null) {
                                Modifier.testTag("${stepTagPrefix}_step_${option.label}")
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth >= 360.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AxisNudgeRowChrome(
                        value = firstValue,
                        onValueChange = onFirstChange,
                        label = firstLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_x" },
                    ) { fieldModifier ->
                        ThemedTextField(
                            value = firstValue,
                            onValueChange = onFirstChange,
                            label = { Text(firstLabel) },
                            isError = firstError != null,
                            errorMessage = firstError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = fieldModifier
                                .worldTextInputFocus(host.worldInput)
                                .then(if (firstTag != null) Modifier.testTag(firstTag) else Modifier),
                        )
                    }
                    AxisNudgeRowChrome(
                        value = secondValue,
                        onValueChange = onSecondChange,
                        label = secondLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_y" },
                    ) { fieldModifier ->
                        ThemedTextField(
                            value = secondValue,
                            onValueChange = onSecondChange,
                            label = { Text(secondLabel) },
                            isError = secondError != null,
                            errorMessage = secondError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = fieldModifier
                                .worldTextInputFocus(host.worldInput)
                                .then(if (secondTag != null) Modifier.testTag(secondTag) else Modifier),
                        )
                    }
                    AxisNudgeRowChrome(
                        value = thirdValue,
                        onValueChange = onThirdChange,
                        label = thirdLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_z" },
                    ) { fieldModifier ->
                        ThemedTextField(
                            value = thirdValue,
                            onValueChange = onThirdChange,
                            label = { Text(thirdLabel) },
                            isError = thirdError != null,
                            errorMessage = thirdError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = fieldModifier
                                .worldTextInputFocus(host.worldInput)
                                .then(if (thirdTag != null) Modifier.testTag(thirdTag) else Modifier),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AxisNudgeStackedChrome(
                        value = firstValue,
                        onValueChange = onFirstChange,
                        label = firstLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_x" },
                    ) {
                        ThemedTextField(
                            value = firstValue,
                            onValueChange = onFirstChange,
                            label = { Text(firstLabel) },
                            isError = firstError != null,
                            errorMessage = firstError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .then(if (firstTag != null) Modifier.testTag(firstTag) else Modifier),
                        )
                    }
                    AxisNudgeStackedChrome(
                        value = secondValue,
                        onValueChange = onSecondChange,
                        label = secondLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_y" },
                    ) {
                        ThemedTextField(
                            value = secondValue,
                            onValueChange = onSecondChange,
                            label = { Text(secondLabel) },
                            isError = secondError != null,
                            errorMessage = secondError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .then(if (secondTag != null) Modifier.testTag(secondTag) else Modifier),
                        )
                    }
                    AxisNudgeStackedChrome(
                        value = thirdValue,
                        onValueChange = onThirdChange,
                        label = thirdLabel,
                        stepOption = activeStep,
                        decimals = decimals,
                        valueRange = valueRange,
                        nudgeTagPrefix = stepTagPrefix?.let { "${it}_z" },
                    ) {
                        ThemedTextField(
                            value = thirdValue,
                            onValueChange = onThirdChange,
                            label = { Text(thirdLabel) },
                            isError = thirdError != null,
                            errorMessage = thirdError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
                                .then(if (thirdTag != null) Modifier.testTag(thirdTag) else Modifier),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AxisNudgeRowChrome(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    stepOption: AxisStepOption,
    decimals: Int,
    valueRange: ClosedFloatingPointRange<Float>?,
    nudgeTagPrefix: String?,
    fieldContent: @Composable (Modifier) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val decCd = stringResource(R.string.world_build_axis_decrease_cd, label, stepOption.label)
    val incCd = stringResource(R.string.world_build_axis_increase_cd, label, stepOption.label)
    val decTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_dec") else Modifier
    val incTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_inc") else Modifier

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainer,
            border = BorderStroke(1.dp, cs.outlineVariant),
        ) {
            ThemedIconButton(
                onClick = {
                    performHaptic(HapticEffect.SLIDER_STEP)
                    onValueChange(nudgeAxisDecimal(value, -stepOption.step, decimals, valueRange))
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .then(decTagModifier),
            ) {
                Icon(
                    imageVector = Icons.Filled.Remove,
                    contentDescription = decCd,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        fieldContent(Modifier.weight(1f))
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainer,
            border = BorderStroke(1.dp, cs.outlineVariant),
        ) {
            ThemedIconButton(
                onClick = {
                    performHaptic(HapticEffect.SLIDER_STEP)
                    onValueChange(nudgeAxisDecimal(value, stepOption.step, decimals, valueRange))
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .then(incTagModifier),
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = incCd,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun AxisNudgeStackedChrome(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    stepOption: AxisStepOption,
    decimals: Int,
    valueRange: ClosedFloatingPointRange<Float>?,
    nudgeTagPrefix: String?,
    fieldContent: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val performHaptic = rememberHapticPerformer()
    val decCd = stringResource(R.string.world_build_axis_decrease_cd, label, stepOption.label)
    val incCd = stringResource(R.string.world_build_axis_increase_cd, label, stepOption.label)
    val decTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_dec") else Modifier
    val incTagModifier = if (nudgeTagPrefix != null) Modifier.testTag("${nudgeTagPrefix}_inc") else Modifier

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        fieldContent()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.weight(1f),
            ) {
                ThemedIconButton(
                    onClick = {
                        performHaptic(HapticEffect.SLIDER_STEP)
                        onValueChange(nudgeAxisDecimal(value, -stepOption.step, decimals, valueRange))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .then(decTagModifier),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Remove,
                        contentDescription = decCd,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.weight(1f),
            ) {
                ThemedIconButton(
                    onClick = {
                        performHaptic(HapticEffect.SLIDER_STEP)
                        onValueChange(nudgeAxisDecimal(value, stepOption.step, decimals, valueRange))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .then(incTagModifier),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = incCd,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FlagToggle(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    ThemedSwitchRow(
        title = label,
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
    )
}

@Composable
private fun ShapeSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    defaultValue: Float = 0f,
    host: ViewerHost? = null,
    onValueChange: (Float) -> Unit,
) {
    ThemedLabeledSlider(
        label = label,
        value = value.coerceIn(range.start, range.endInclusive),
        onValueChange = onValueChange,
        valueRange = range,
        valueFormatter = { LocaleFormatters.formatDecimal(it, decimals = 2) },
        precisionStep = 0.01f,
        defaultValue = defaultValue.coerceIn(range.start, range.endInclusive),
        allowDirectInput = true,
        worldInput = host?.worldInput,
    )
}

@Composable
private fun TextureModeToggle(
    mode: TextureEditMode,
    onModeChange: (TextureEditMode) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("build_texture_mode_toggle"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val modes =
                listOf(
                    TextureEditMode.LEGACY to R.string.world_build_studio_mode_legacy,
                    TextureEditMode.PBR to R.string.world_build_studio_mode_pbr,
                )
            modes.forEach { (entry, labelRes) ->
                val active = mode == entry
                val shape = MaterialTheme.shapes.small
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(shape)
                        .background(if (active) cs.primaryContainer.copy(alpha = 0.22f) else Color.Transparent)
                        .then(
                            if (active) {
                                Modifier.border(1.dp, cs.primaryContainer.copy(alpha = 0.65f), shape)
                            } else {
                                Modifier
                            },
                        ).semantics { selected = active }
                        .clickable(role = Role.Tab) { onModeChange(entry) }
                        .testTag(
                            if (entry ==
                                TextureEditMode.LEGACY
                            ) {
                                "build_texture_mode_legacy"
                            } else {
                                "build_texture_mode_pbr"
                            },
                        ),
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) cs.primary else cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private data class AssetPickerRequest(
    val assetType: Int,
    val title: String,
    val onPicked: (assetId: UUID, itemName: String) -> Unit,
)

private enum class BulkScriptAction {
    RESET_ALL,
    STOP_ALL,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BuildStudioContentsTab(
    host: ViewerHost,
    selectedObject: SimObject,
    inspectInfo: ObjectInspectInfo?,
    items: List<TaskInventoryItem>?,
    loadState: TaskInventoryLoadState?,
    scriptStatusMap: Map<Pair<UUID, UUID>, ScriptRunStatus>,
    isConnected: Boolean,
    disconnectedMsg: String,
    copyingContents: Boolean = false,
    copyWearFeedback: AsyncActionFeedback = AsyncActionFeedback.Idle,
    onClearCopyWearError: () -> Unit = {},
    onCopyWearError: (String) -> Unit = {},
    onShowAddItemDialog: () -> Unit = {},
    onEditScript: (TaskInventoryItem) -> Unit = {},
    onViewNotecard: (TaskInventoryItem) -> Unit = {},
    onRequestDeleteItem: (TaskInventoryItem) -> Unit = {},
    onStatus: (String, Boolean) -> Unit = { _, _ -> },
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val objId = selectedObject.fullId
    val boxName = inspectInfo?.name?.ifBlank { null } ?: "Object #${selectedObject.localId}"
    val scriptItems = remember(items) { items?.filter { it.isScript }.orEmpty() }
    var pendingBulkScriptAction by remember(selectedObject.localId) {
        mutableStateOf<BulkScriptAction?>(null)
    }
    val runningLabel = stringResource(R.string.world_build_studio_script_status_running)
    val stoppedLabel = stringResource(R.string.world_build_studio_script_status_stopped)
    val runScriptContentDesc = stringResource(R.string.world_build_studio_script_run)
    val stopScriptContentDesc = stringResource(R.string.world_build_studio_script_stop)
    val resetScriptContentDesc = stringResource(R.string.world_build_studio_script_reset)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThemedSectionTitle("Object Contents (${items?.size ?: "…"})")
        ThemedIconButton(
            enabled = isConnected,
            onClick = {
                val _ = runConnectedSessionAction(
                    session = session,
                    disconnectedMessage = disconnectedMsg,
                    onDisconnected = { onStatus(it, true) },
                ) {
                    session.requestTaskInventory(selectedObject.localId)
                }
            },
            modifier =
            Modifier
                .defaultMinSize(
                    minWidth = 48.dp,
                    minHeight = 48.dp,
                ).testTag("contents_refresh"),
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = "Refresh contents")
        }
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedButton(
            enabled = isConnected,
            onClick = {
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { onStatus(it, true) },
                    ) {
                        session.createTaskScript(selectedObject.localId)
                    }
                ) {
                    onStatus("Created New Script in prim", false)
                }
            },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_new_script"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text(stringResource(R.string.world_build_studio_new_script))
        }
        ThemedButton(
            enabled = isConnected,
            onClick = onShowAddItemDialog,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_add_item"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(
                Icons.Filled.Inventory2,
                contentDescription = null,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text(stringResource(R.string.world_build_studio_add_item))
        }
    }
    if (scriptItems.isNotEmpty() && objId != null) {
        val runAllStatusMsg = pluralStringResource(
            R.plurals.world_build_studio_scripts_run_all_status,
            scriptItems.size,
            scriptItems.size,
            boxName,
        )
        Surface(
            color = cs.surfaceContainerLow,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().testTag("contents_scripts_strip"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.world_build_studio_scripts_section_title, scriptItems.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        enabled = isConnected,
                        onClick = { pendingBulkScriptAction = BulkScriptAction.RESET_ALL },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_scripts_reset_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(stringResource(R.string.world_build_studio_scripts_reset_all))
                    }
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = { onStatus(it, true) },
                                ) {
                                    for (script in scriptItems) {
                                        session.setScriptRunning(objId, script.itemId, running = true)
                                    }
                                }
                            ) {
                                onStatus(runAllStatusMsg, false)
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_scripts_run_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(stringResource(R.string.world_build_studio_scripts_run_all))
                    }
                    ThemedButton(
                        enabled = isConnected,
                        onClick = { pendingBulkScriptAction = BulkScriptAction.STOP_ALL },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("contents_scripts_stop_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(
                            Icons.Filled.Stop,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(stringResource(R.string.world_build_studio_scripts_stop_all))
                    }
                }
            }
        }
    }
    if (!items.isNullOrEmpty()) {
        val copyingContentsLabel = stringResource(R.string.world_build_studio_copying_contents)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                enabled = isConnected && !copyingContents,
                onClick = {
                    onClearCopyWearError()
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = {
                                onCopyWearError(it)
                                onStatus(it, true)
                            },
                        ) {
                            host.unpackRezzedObject(selectedObject, boxName, alsoWear = false)
                        }
                    ) {
                        onStatus(
                            "Copying ${items.size} item${if (items.size == 1) "" else "s"} to Inventory…",
                            false,
                        )
                    }
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("contents_copy_to_inventory"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.world_build_studio_copy_all_to_inventory))
            }
            ThemedButton(
                enabled = isConnected && !copyingContents,
                onClick = {
                    onClearCopyWearError()
                    if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = {
                                onCopyWearError(it)
                                onStatus(it, true)
                            },
                        ) {
                            host.unpackRezzedObject(selectedObject, boxName, alsoWear = true)
                        }
                    ) {
                        onStatus(
                            "Copying & wearing ${items.size} item${if (items.size == 1) "" else "s"}…",
                            false,
                        )
                    }
                },
                modifier =
                Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("contents_copy_and_wear"),
            ) {
                Text(stringResource(R.string.world_build_studio_copy_and_wear))
            }
        }
        if (copyWearFeedback is AsyncActionFeedback.Running) {
            val runningLabel = copyWearFeedback.label
                ?.takeIf { it.isNotBlank() }
                ?: copyingContentsLabel
            LinkpointLoadingState(
                layout = LinkpointLoadingLayout.Inline,
                label = runningLabel,
                modifier = Modifier.testTag("contents_copying_indicator"),
            )
        } else {
            LinkpointInlineStatusBanner(
                feedback = copyWearFeedback,
                onDismiss = {
                    onClearCopyWearError()
                    host.dismissUnpackProgress()
                },
                testTag = "contents_copy_wear_feedback",
            )
        }
    }
    when {
        loadState is TaskInventoryLoadState.Failed -> {
            Surface(
                color = cs.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier =
                Modifier.fillMaxWidth().linkpointPoliteStatus().testTag(
                    "contents_error_banner",
                ),
            ) {
                Row(
                    modifier =
                    Modifier.fillMaxWidth().padding(
                        horizontal = 12.dp,
                        vertical = 10.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = cs.onErrorContainer,
                    )
                    Text(
                        text = loadState.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedButton(
                        enabled = isConnected,
                        onClick = {
                            val _ = runConnectedSessionAction(
                                session = session,
                                disconnectedMessage = disconnectedMsg,
                                onDisconnected = { onStatus(it, true) },
                            ) {
                                session.requestTaskInventory(selectedObject.localId)
                            }
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minHeight = 48.dp,
                            ).testTag("contents_retry"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Text(
                            stringResource(R.string.action_retry),
                            color = cs.onErrorContainer.copy(alpha = if (isConnected) 1f else 0.5f),
                        )
                    }
                }
            }
        }

        loadState is TaskInventoryLoadState.Loading || items == null -> {
            Text(
                stringResource(R.string.world_build_studio_loading_object_contents_from_simulator),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.linkpointPoliteStatus(),
            )
        }

        items.isEmpty() -> {
            Text(
                stringResource(R.string.world_build_studio_object_contains_no_items),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }

        else -> {
            for (item in items) {
                val runStatus = if (item.isScript) scriptStatusMap[objId to item.itemId] else null
                val scriptStartedMsg = if (item.isScript) {
                    stringResource(R.string.world_build_studio_script_started_status, item.name)
                } else {
                    ""
                }
                val scriptStoppedMsg = if (item.isScript) {
                    stringResource(R.string.world_build_studio_script_stopped_status, item.name)
                } else {
                    ""
                }
                val scriptResetMsg = if (item.isScript) {
                    stringResource(R.string.world_build_studio_script_reset_status, item.name)
                } else {
                    ""
                }
                Surface(
                    color = cs.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier =
                        Modifier.fillMaxWidth().padding(
                            horizontal = 10.dp,
                            vertical = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector =
                                if (item.isScript) {
                                    Icons.Filled.Code
                                } else {
                                    Icons.Filled.Description
                                },
                                contentDescription = item.typeLabel,
                                tint = if (item.isScript) cs.primary else cs.onSurfaceVariant,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val runSuffix =
                                    runStatus
                                        ?.let { " · " + if (it.running) runningLabel else stoppedLabel }
                                        .orEmpty()
                                Text(
                                    "${item.typeLabel}$runSuffix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (item.isScript) {
                                val isScriptRunning = runStatus?.running == true
                                ThemedIconButton(
                                    enabled = isConnected && objId != null,
                                    onClick = {
                                        val targetObjectId = objId ?: return@ThemedIconButton
                                        val nextRunning = !isScriptRunning
                                        if (runConnectedSessionAction(
                                                session = session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { onStatus(it, true) },
                                            ) {
                                                session.setScriptRunning(targetObjectId, item.itemId, nextRunning)
                                            }
                                        ) {
                                            onStatus(
                                                if (nextRunning) scriptStartedMsg else scriptStoppedMsg,
                                                false,
                                            )
                                        }
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minWidth = 48.dp,
                                            minHeight = 48.dp,
                                        ).testTag("contents_script_toggle_running"),
                                ) {
                                    Icon(
                                        imageVector = if (isScriptRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                        contentDescription = if (isScriptRunning) {
                                            stopScriptContentDesc
                                        } else {
                                            runScriptContentDesc
                                        },
                                        tint = if (isScriptRunning) cs.error else cs.primary,
                                    )
                                }
                                ThemedIconButton(
                                    enabled = isConnected && objId != null,
                                    onClick = {
                                        val targetObjectId = objId ?: return@ThemedIconButton
                                        if (runConnectedSessionAction(
                                                session = session,
                                                disconnectedMessage = disconnectedMsg,
                                                onDisconnected = { onStatus(it, true) },
                                            ) {
                                                session.resetScript(targetObjectId, item.itemId)
                                            }
                                        ) {
                                            onStatus(scriptResetMsg, false)
                                        }
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minWidth = 48.dp,
                                            minHeight = 48.dp,
                                        ).testTag("contents_script_reset"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = resetScriptContentDesc,
                                        tint = cs.primary,
                                    )
                                }
                                ThemedButton(
                                    onClick = { onEditScript(item) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minHeight = 48.dp,
                                        ).testTag("contents_edit_script"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(
                                        stringResource(
                                            if (item.canModify) {
                                                R.string.world_build_studio_edit
                                            } else {
                                                R.string.world_build_studio_inspect
                                            },
                                        ),
                                    )
                                }
                            } else if (item.isNotecard) {
                                ThemedButton(
                                    onClick = { onViewNotecard(item) },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(
                                            minHeight = 48.dp,
                                        ).testTag("contents_read_notecard"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) { Text(stringResource(R.string.world_build_studio_read)) }
                            }
                            ThemedIconButton(
                                enabled = isConnected,
                                onClick = {
                                    if (!session.isConnected()) {
                                        onStatus(disconnectedMsg, true)
                                        return@ThemedIconButton
                                    }
                                    scope.launch {
                                        val copyResult = runCatching {
                                            host.copyTaskItemToInventory(selectedObject, item)
                                        }
                                        val err = copyResult.exceptionOrNull()
                                        if (err is CancellationException) throw err
                                        if (err != null) {
                                            onStatus(
                                                if (err is IllegalStateException && !session.isConnected()) {
                                                    disconnectedMsg
                                                } else {
                                                    err.message ?: "Could not copy ${item.name} to Inventory"
                                                },
                                                true,
                                            )
                                        } else {
                                            onStatus("Copied ${item.name} to Inventory", false)
                                        }
                                    }
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minWidth = 48.dp,
                                        minHeight = 48.dp,
                                    ).testTag("contents_copy_item"),
                            ) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = "Copy item to inventory",
                                    tint = cs.primary,
                                )
                            }
                            ThemedIconButton(
                                enabled = isConnected,
                                onClick = { onRequestDeleteItem(item) },
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minWidth = 48.dp,
                                        minHeight = 48.dp,
                                    ).testTag("contents_delete_item"),
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "Remove item",
                                    tint = cs.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val bulkAction = pendingBulkScriptAction
    if (bulkAction != null && scriptItems.isNotEmpty() && objId != null) {
        val count = scriptItems.size
        val title = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> stringResource(R.string.world_build_studio_scripts_reset_all_confirm_title)
            BulkScriptAction.STOP_ALL -> stringResource(R.string.world_build_studio_scripts_stop_all_confirm_title)
        }
        val message = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_reset_all_confirm_message,
                count,
                count,
                boxName,
            )

            BulkScriptAction.STOP_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_stop_all_confirm_message,
                count,
                count,
                boxName,
            )
        }
        val confirmLabel = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> stringResource(R.string.world_build_studio_scripts_reset_all)
            BulkScriptAction.STOP_ALL -> stringResource(R.string.world_build_studio_scripts_stop_all)
        }
        val statusMsg = when (bulkAction) {
            BulkScriptAction.RESET_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_reset_all_status,
                count,
                count,
                boxName,
            )

            BulkScriptAction.STOP_ALL -> pluralStringResource(
                R.plurals.world_build_studio_scripts_stop_all_status,
                count,
                count,
                boxName,
            )
        }
        ConfirmDestructiveDialog(
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            onConfirm = {
                pendingBulkScriptAction = null
                if (runConnectedSessionAction(
                        session = session,
                        disconnectedMessage = disconnectedMsg,
                        onDisconnected = { onStatus(it, true) },
                    ) {
                        for (script in scriptItems) {
                            when (bulkAction) {
                                BulkScriptAction.RESET_ALL -> session.resetScript(objId, script.itemId)
                                BulkScriptAction.STOP_ALL -> session.setScriptRunning(objId, script.itemId, running = false)
                            }
                        }
                    }
                ) {
                    onStatus(statusMsg, false)
                }
            },
            onDismiss = { pendingBulkScriptAction = null },
            confirmTestTag = "contents_scripts_confirm_action",
            dismissTestTag = "contents_scripts_dismiss_action",
        )
    }
}

@Composable
private fun BuildStudioStatusBanner(
    status: BuildStudioStatus,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = if (status.isError) cs.errorContainer else cs.primaryContainer
    val contentColor = if (status.isError) cs.onErrorContainer else cs.onPrimaryContainer
    val borderColor = if (status.isError) cs.error.copy(alpha = 0.25f) else cs.primary.copy(alpha = 0.25f)
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, borderColor),
        modifier =
        modifier
            .fillMaxWidth()
            .testTag(if (status.isError) "build_status_error" else "build_status_success"),
    ) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (status.isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = contentColor,
            )
            Text(
                text = status.message,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                modifier =
                Modifier
                    .weight(1f)
                    .linkpointPoliteStatus(),
            )
        }
    }
}

@Composable
private fun BuildStudioPbrSection(
    host: ViewerHost,
    liveObject: SimObject,
    faceIdx: Int,
    faceCount: Int,
    sceneVersion: Long,
    capabilities: Map<String, String>,
    inventoryState: InventoryState,
    isConnected: Boolean,
    disconnectedMsg: String,
    onOpenAssetPicker: (assetType: Int, title: String, onPicked: (UUID, String) -> Unit) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onSceneVersionRefresh: () -> Unit,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val hasModifyCap = remember(capabilities) { BuildStudioTextureLogic.hasModifyMaterialCapability(capabilities) }
    val capabilityUnavailableMsg = stringResource(R.string.world_build_studio_pbr_capability_unavailable)
    val pickMaterialTitle = stringResource(R.string.world_build_studio_picker_title_material)
    val pickTextureTitle = stringResource(R.string.world_build_studio_picker_title_texture)
    val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)

    val inspectionFaceIdx =
        remember(faceIdx, liveObject.materialIds, faceCount) {
            BuildStudioTextureLogic.resolveInspectionFaceIndex(faceIdx, liveObject.materialIds, faceCount)
        }
    val sceneFaceMaterialId =
        remember(liveObject.materialIds, inspectionFaceIdx) {
            BuildStudioTextureLogic.resolveFaceMaterialId(liveObject.materialIds, inspectionFaceIdx)
        }
    var appliedBaseMaterialOverride by remember(liveObject.localId, faceIdx, sceneFaceMaterialId) {
        mutableStateOf<UUID?>(null)
    }
    val faceMaterialId = sceneFaceMaterialId ?: appliedBaseMaterialOverride
    val faceOverride =
        remember(liveObject.localId, inspectionFaceIdx, sceneVersion) {
            session.scene.overridesFor(liveObject.localId)?.get(inspectionFaceIdx)
        }

    var fetchedBaseMaterial by remember(faceMaterialId) {
        mutableStateOf<GltfMaterial?>(faceMaterialId?.let { host.materials.peek(it) })
    }
    var loadingBaseMaterial by remember(faceMaterialId) { mutableStateOf(false) }

    LaunchedEffect(faceMaterialId) {
        val matId = faceMaterialId
        if (matId == null || matId == Llsd.NIL_UUID || matId == BLANK_MATERIAL_ASSET_ID) {
            fetchedBaseMaterial = null
            loadingBaseMaterial = false
            return@LaunchedEffect
        }
        val cached = host.materials.peek(matId)
        if (cached != null) {
            fetchedBaseMaterial = cached
            loadingBaseMaterial = false
            return@LaunchedEffect
        }
        loadingBaseMaterial = true
        val deferred = host.materials.request(matId)
        val result = deferred?.await()
        loadingBaseMaterial = false
        if (result != null) {
            result
                .onSuccess { fetchedBaseMaterial = it }
                .onFailure { err -> onStatus(err.message ?: "Failed to load base material asset", true) }
        }
    }

    val resolvedState =
        remember(fetchedBaseMaterial, faceOverride, faceMaterialId) {
            resolveEditorState(fetchedBaseMaterial, faceOverride, faceMaterialId)
        }
    var editorState by remember(liveObject.localId, faceIdx, resolvedState) {
        mutableStateOf(resolvedState)
    }
    var pbrCommitInFlight by remember(liveObject.localId) { mutableStateOf(false) }

    var baseMatUuidStr by remember(liveObject.localId, faceIdx, faceMaterialId) {
        mutableStateOf(faceMaterialId?.toString().orEmpty())
    }
    var pickedBaseMatName by remember(liveObject.localId, faceIdx, faceMaterialId) {
        mutableStateOf<String?>(null)
    }
    var showBaseManualUuid by remember(liveObject.localId, faceIdx) { mutableStateOf(false) }
    var baseMatUuidError by remember(liveObject.localId, faceIdx) { mutableStateOf<String?>(null) }

    var metallic by remember(editorState) { mutableFloatStateOf(editorState.material.metallicFactor) }
    var roughness by remember(editorState) { mutableFloatStateOf(editorState.material.roughnessFactor) }
    var transparency by remember(editorState) { mutableFloatStateOf(editorState.transparency) }
    var baseR by remember(editorState) { mutableFloatStateOf(editorState.material.baseColor.getOrElse(0) { 1f }) }
    var baseG by remember(editorState) { mutableFloatStateOf(editorState.material.baseColor.getOrElse(1) { 1f }) }
    var baseB by remember(editorState) { mutableFloatStateOf(editorState.material.baseColor.getOrElse(2) { 1f }) }
    var emissiveR by remember(editorState) { mutableFloatStateOf(editorState.material.emissive.getOrElse(0) { 0f }) }
    var emissiveG by remember(editorState) { mutableFloatStateOf(editorState.material.emissive.getOrElse(1) { 0f }) }
    var emissiveB by remember(editorState) { mutableFloatStateOf(editorState.material.emissive.getOrElse(2) { 0f }) }
    var alphaCutoff by remember(editorState) { mutableFloatStateOf(editorState.material.alphaCutoff) }

    var texBaseColorStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.BASE_COLOR]
                ?.toString()
                .orEmpty(),
        )
    }
    var texMetallicRoughnessStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.METALLIC_ROUGHNESS]
                ?.toString()
                .orEmpty(),
        )
    }
    var texNormalStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.NORMAL]
                ?.toString()
                .orEmpty(),
        )
    }
    var texEmissiveStr by remember(editorState) {
        mutableStateOf(
            editorState.material.textures[TextureSlot.EMISSIVE]
                ?.toString()
                .orEmpty(),
        )
    }

    val controlsEnabled =
        isConnected && BuildStudioTextureLogic.canCommitPbrEdit(editorState, hasModifyCap, pbrCommitInFlight)

    fun applyBaseMaterial(parsed: UUID) {
        if (!session.isConnected()) {
            onStatus(disconnectedMsg, true)
            return
        }
        if (!hasModifyCap) {
            onStatus(capabilityUnavailableMsg, true)
            return
        }
        val objectId = liveObject.fullId
        if (objectId == null) {
            onStatus("Object UUID unavailable", true)
            return
        }
        val targetFaces = BuildStudioTextureLogic.resolveTargetFaces(faceIdx, faceCount)
        val targetLabel = BuildStudioTextureLogic.formatTargetFaceLabel(faceIdx, faceCount)
        scope.launch {
            pbrCommitInFlight = true
            try {
                var queuedAny = false
                for (side in targetFaces) {
                    val queued =
                        try {
                            session.queueFaceMaterialApply(objectId, side, parsed)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                    if (queued) queuedAny = true
                }
                val flushed =
                    queuedAny &&
                        try {
                            session.flushMaterialUpdates()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                if (flushed) {
                    appliedBaseMaterialOverride = parsed
                    host.materials.request(parsed)
                    onSceneVersionRefresh()
                    onStatus("Applied base material to $targetLabel", false)
                } else {
                    onStatus("Failed to apply base material to $targetLabel", true)
                }
            } finally {
                pbrCommitInFlight = false
            }
        }
    }

    fun commitPbrEdit(edit: MaterialEdit) {
        if (!session.isConnected()) {
            onStatus(disconnectedMsg, true)
            return
        }
        when (val plan = BuildStudioTextureLogic.preparePbrCommit(editorState, edit, hasModifyCap, pbrCommitInFlight)) {
            is PbrCommitPlan.Blocked -> {
                if (plan.reason == PbrBlockReason.MISSING_CAPABILITY) {
                    onStatus(capabilityUnavailableMsg, true)
                }
                return
            }

            is PbrCommitPlan.Ready -> {
                val objectId = liveObject.fullId
                if (objectId == null) {
                    onStatus("Object UUID unavailable", true)
                    return
                }
                val targetFaces = BuildStudioTextureLogic.resolveTargetFaces(faceIdx, faceCount)
                val targetLabel = BuildStudioTextureLogic.formatTargetFaceLabel(faceIdx, faceCount)
                val previousState = editorState
                editorState = plan.nextState
                scope.launch {
                    pbrCommitInFlight = true
                    try {
                        val succeeded =
                            try {
                                session.commitFacesMaterialEdit(objectId, targetFaces, plan.document)
                            } catch (e: CancellationException) {
                                editorState = previousState
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                        editorState =
                            BuildStudioTextureLogic.resolvePbrCommitOutcome(
                                previousState = previousState,
                                nextState = plan.nextState,
                                succeeded = succeeded,
                            )
                        if (succeeded) {
                            onSceneVersionRefresh()
                            onStatus("Committed PBR override to $targetLabel", false)
                        } else {
                            onStatus("Commit failed for $targetLabel. Reverted to last saved values.", true)
                        }
                    } finally {
                        pbrCommitInFlight = false
                    }
                }
            }
        }
    }

    if (!hasModifyCap) {
        Surface(
            color = cs.errorContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().testTag("build_pbr_cap_unavailable"),
        ) {
            Text(
                text = capabilityUnavailableMsg,
                style = MaterialTheme.typography.labelMedium,
                color = cs.onErrorContainer,
                modifier = Modifier.padding(10.dp).linkpointPoliteStatus(),
            )
        }
    }

    // Base Material Card
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("build_pbr_base_card"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.world_build_studio_pbr_base_material),
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurface,
                )
                val isActiveBadge =
                    editorState.faceState == MaterialFaceState.OVERRIDE ||
                        editorState.faceState == MaterialFaceState.BASE_ONLY
                Surface(
                    color = if (isActiveBadge) cs.primaryContainer.copy(alpha = 0.18f) else cs.surfaceContainerHighest,
                    shape = MaterialTheme.shapes.extraSmall,
                    border =
                    BorderStroke(
                        1.dp,
                        if (isActiveBadge) {
                            cs.primaryContainer.copy(
                                alpha = 0.5f,
                            )
                        } else {
                            cs.outlineVariant.copy(alpha = 0.5f)
                        },
                    ),
                    modifier = Modifier.testTag("build_pbr_face_state"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier =
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isActiveBadge) cs.primary else cs.onSurfaceVariant),
                        )
                        Text(
                            text = stringResource(BuildStudioTextureLogic.faceStateLabelRes(editorState.faceState)),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isActiveBadge) cs.primary else cs.onSurfaceVariant,
                        )
                    }
                }
            }

            if (loadingBaseMaterial) {
                Text(
                    text = stringResource(R.string.world_build_studio_pbr_loading_base),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            val resolvedBaseName =
                remember(inventoryState, baseMatUuidStr, pickedBaseMatName) {
                    pickedBaseMatName
                        ?: BuildStudioTextureLogic.resolveAssetDisplayName(
                            inventoryState,
                            BuildStudioTextureLogic.parseRequiredUuid(baseMatUuidStr),
                        )
                }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Layers,
                    contentDescription = null,
                    tint = cs.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text =
                        resolvedBaseName
                            ?: if (baseMatUuidStr.isBlank()) {
                                stringResource(R.string.world_build_studio_no_asset_selected)
                            } else {
                                stringResource(R.string.world_build_studio_custom_uuid)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("build_pbr_base_name"),
                    )
                    ThemedButton(
                        onClick = { showBaseManualUuid = !showBaseManualUuid },
                        variant = ThemedButtonVariant.TEXT,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("build_pbr_base_manual_toggle"),
                    ) {
                        Text(
                            stringResource(
                                if (showBaseManualUuid) {
                                    R.string.world_build_studio_hide_uuid
                                } else {
                                    R.string.world_build_studio_manual_uuid
                                },
                            ),
                        )
                    }
                }
                ThemedButton(
                    enabled = isConnected && !pbrCommitInFlight,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        onOpenAssetPicker(InventoryActionLogic.ASSET_MATERIAL, pickMaterialTitle) { assetId, itemName ->
                            baseMatUuidStr = assetId.toString()
                            pickedBaseMatName = itemName
                            baseMatUuidError = null
                            applyBaseMaterial(assetId)
                        }
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("build_pbr_base_browse"),
                ) {
                    Text(stringResource(R.string.world_build_studio_browse))
                }
            }

            if (showBaseManualUuid || baseMatUuidError != null) {
                ThemedTextField(
                    value = baseMatUuidStr,
                    onValueChange = {
                        baseMatUuidStr = it.trim()
                        pickedBaseMatName = null
                        baseMatUuidError = null
                    },
                    label = { Text(stringResource(R.string.world_build_studio_pbr_base_material_uuid)) },
                    isError = baseMatUuidError != null,
                    errorMessage = baseMatUuidError,
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("build_pbr_base_uuid"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    enabled = isConnected && !pbrCommitInFlight,
                    onClick = {
                        val parsed = BuildStudioTextureLogic.parseRequiredUuid(baseMatUuidStr)
                        if (parsed == null) {
                            baseMatUuidError = invalidUuidMsg
                            showBaseManualUuid = true
                            onStatus("Enter a valid Base Material UUID", true)
                            return@ThemedButton
                        }
                        baseMatUuidError = null
                        applyBaseMaterial(parsed)
                    },
                    modifier =
                    Modifier
                        .weight(
                            1f,
                        ).defaultMinSize(minHeight = 48.dp)
                        .testTag("build_pbr_apply_material"),
                ) {
                    Text(stringResource(R.string.world_build_studio_pbr_apply_material))
                }

                ThemedButton(
                    enabled = isConnected && !pbrCommitInFlight,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        if (!session.isConnected()) {
                            onStatus(disconnectedMsg, true)
                            return@ThemedButton
                        }
                        if (!hasModifyCap) {
                            onStatus(capabilityUnavailableMsg, true)
                            return@ThemedButton
                        }
                        val objectId = liveObject.fullId
                        if (objectId == null) {
                            onStatus("Object UUID unavailable", true)
                            return@ThemedButton
                        }
                        val targetFaces = BuildStudioTextureLogic.resolveTargetFaces(faceIdx, faceCount)
                        val targetLabel = BuildStudioTextureLogic.formatTargetFaceLabel(faceIdx, faceCount)
                        scope.launch {
                            pbrCommitInFlight = true
                            try {
                                var queuedAny = false
                                for (side in targetFaces) {
                                    val queued =
                                        try {
                                            session.queueFaceMaterialApply(objectId, side, Llsd.NIL_UUID)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            false
                                        }
                                    if (queued) queuedAny = true
                                }
                                val flushed =
                                    queuedAny &&
                                        try {
                                            session.flushMaterialUpdates()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            false
                                        }
                                if (flushed) {
                                    appliedBaseMaterialOverride = null
                                    onSceneVersionRefresh()
                                    onStatus("Cleared PBR override on $targetLabel", false)
                                } else {
                                    onStatus("Failed to clear PBR override on $targetLabel", true)
                                }
                            } finally {
                                pbrCommitInFlight = false
                            }
                        }
                    },
                    modifier =
                    Modifier
                        .weight(
                            1f,
                        ).defaultMinSize(minHeight = 48.dp)
                        .testTag("build_pbr_clear_override"),
                ) {
                    Text(stringResource(R.string.world_build_studio_pbr_clear_override))
                }
            }
        }
    }

    if (!editorState.editable) {
        Surface(
            color = cs.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth().testTag("build_pbr_disabled_prompt"),
        ) {
            Text(
                text = stringResource(R.string.world_build_studio_pbr_apply_base_prompt),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(10.dp),
            )
        }
    }

    // Surface Overrides
    ThemedSectionTitle(stringResource(R.string.world_build_studio_pbr_surface_overrides))
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_metallic),
        value = metallic.coerceIn(0f, 1f),
        onValueChange = { metallic = it },
        valueRange = 0f..1f,
        enabled = controlsEnabled,
        valueFormatter = { "%.2f".format(it) },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.MetallicFactor(metallic)) },
        modifier = Modifier.testTag("build_pbr_metallic"),
    )
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_roughness),
        value = roughness.coerceIn(0f, 1f),
        onValueChange = { roughness = it },
        valueRange = 0f..1f,
        enabled = controlsEnabled,
        valueFormatter = { "%.2f".format(it) },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.RoughnessFactor(roughness)) },
        modifier = Modifier.testTag("build_pbr_roughness"),
    )
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_transparency),
        value = transparency.coerceIn(0f, 100f),
        onValueChange = { transparency = it },
        valueRange = 0f..100f,
        enabled = controlsEnabled,
        valueFormatter = { "${it.roundToInt()}%" },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.Transparency(transparency)) },
        modifier = Modifier.testTag("build_pbr_transparency"),
    )

    // Base Color Card
    PbrColorCard(
        title = stringResource(R.string.world_build_studio_pbr_base_color),
        r = baseR,
        g = baseG,
        b = baseB,
        enabled = controlsEnabled,
        onRChange = { baseR = it },
        onGChange = { baseG = it },
        onBChange = { baseB = it },
        onCommit = { commitPbrEdit(MaterialEdit.BaseColor(floatArrayOf(baseR, baseG, baseB))) },
        testTagPrefix = "build_pbr_base_color",
    )

    // Emissive Color Card
    PbrColorCard(
        title = stringResource(R.string.world_build_studio_pbr_emissive_color),
        r = emissiveR,
        g = emissiveG,
        b = emissiveB,
        enabled = controlsEnabled,
        onRChange = { emissiveR = it },
        onGChange = { emissiveG = it },
        onBChange = { emissiveB = it },
        onCommit = { commitPbrEdit(MaterialEdit.EmissiveColor(floatArrayOf(emissiveR, emissiveG, emissiveB))) },
        testTagPrefix = "build_pbr_emissive_color",
    )

    // Alpha & Rendering
    ThemedSectionTitle(stringResource(R.string.world_build_studio_pbr_alpha_rendering))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val alphaModes =
            listOf(
                AlphaMode.OPAQUE to R.string.world_build_studio_pbr_alpha_opaque,
                AlphaMode.MASK to R.string.world_build_studio_pbr_alpha_mask,
                AlphaMode.BLEND to R.string.world_build_studio_pbr_alpha_blend,
            )
        alphaModes.forEach { (mode, labelRes) ->
            ThemedChip(
                selected = editorState.material.alphaMode == mode,
                enabled = controlsEnabled,
                onClick = { commitPbrEdit(MaterialEdit.AlphaMode(mode)) },
                label = { Text(stringResource(labelRes)) },
                modifier =
                Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("build_pbr_alpha_${mode.name.lowercase()}"),
            )
        }
    }
    ThemedLabeledSlider(
        label = stringResource(R.string.world_build_studio_pbr_alpha_cutoff),
        value = alphaCutoff.coerceIn(0f, 1f),
        onValueChange = { alphaCutoff = it },
        valueRange = 0f..1f,
        enabled = controlsEnabled,
        valueFormatter = { "%.2f".format(it) },
        onValueChangeFinished = { commitPbrEdit(MaterialEdit.AlphaCutoff(alphaCutoff)) },
        modifier = Modifier.testTag("build_pbr_alpha_cutoff"),
    )
    ThemedSwitchRow(
        title = stringResource(R.string.world_build_studio_pbr_double_sided),
        checked = editorState.material.doubleSided,
        enabled = controlsEnabled,
        onCheckedChange = { commitPbrEdit(MaterialEdit.DoubleSided(it)) },
        modifier = Modifier.testTag("build_pbr_double_sided"),
    )

    // PBR Textures
    ThemedSectionTitle(stringResource(R.string.world_build_studio_pbr_textures))
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_base_color_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_base_color),
        value = texBaseColorStr,
        onValueChange = { texBaseColorStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        inventoryState = inventoryState,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texBaseColorStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.BaseColorTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texBaseColorStr)
                .onSuccess { commitPbrEdit(MaterialEdit.BaseColorTexture(it)) }
                .onFailure { onStatus("Invalid Base Color Texture UUID", true) }
        },
        onClear = {
            texBaseColorStr = ""
            commitPbrEdit(MaterialEdit.BaseColorTexture(null))
        },
        testTagPrefix = "build_pbr_tex_base",
    )
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_metallic_roughness_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_metallic_roughness),
        value = texMetallicRoughnessStr,
        onValueChange = { texMetallicRoughnessStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        inventoryState = inventoryState,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texMetallicRoughnessStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.MetallicRoughnessTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texMetallicRoughnessStr)
                .onSuccess { commitPbrEdit(MaterialEdit.MetallicRoughnessTexture(it)) }
                .onFailure { onStatus("Invalid Metallic-Roughness Texture UUID", true) }
        },
        onClear = {
            texMetallicRoughnessStr = ""
            commitPbrEdit(MaterialEdit.MetallicRoughnessTexture(null))
        },
        testTagPrefix = "build_pbr_tex_mr",
    )
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_normal_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_normal),
        value = texNormalStr,
        onValueChange = { texNormalStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        inventoryState = inventoryState,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texNormalStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.NormalTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texNormalStr)
                .onSuccess { commitPbrEdit(MaterialEdit.NormalTexture(it)) }
                .onFailure { onStatus("Invalid Normal Texture UUID", true) }
        },
        onClear = {
            texNormalStr = ""
            commitPbrEdit(MaterialEdit.NormalTexture(null))
        },
        testTagPrefix = "build_pbr_tex_normal",
    )
    PbrTextureSlotRow(
        slotName = stringResource(R.string.world_build_studio_pbr_tex_emissive_short),
        label = stringResource(R.string.world_build_studio_pbr_tex_emissive),
        value = texEmissiveStr,
        onValueChange = { texEmissiveStr = it.trim() },
        enabled = controlsEnabled,
        host = host,
        inventoryState = inventoryState,
        onBrowse = { onPicked ->
            onOpenAssetPicker(InventoryActionLogic.ASSET_TEXTURE, pickTextureTitle) { assetId, itemName ->
                texEmissiveStr = assetId.toString()
                onPicked(itemName)
                commitPbrEdit(MaterialEdit.EmissiveTexture(assetId))
            }
        },
        onApply = {
            BuildStudioTextureLogic
                .parseOptionalUuid(texEmissiveStr)
                .onSuccess { commitPbrEdit(MaterialEdit.EmissiveTexture(it)) }
                .onFailure { onStatus("Invalid Emissive Texture UUID", true) }
        },
        onClear = {
            texEmissiveStr = ""
            commitPbrEdit(MaterialEdit.EmissiveTexture(null))
        },
        testTagPrefix = "build_pbr_tex_emissive",
    )
}

@Composable
internal fun PbrColorCard(
    title: String,
    r: Float,
    g: Float,
    b: Float,
    enabled: Boolean,
    onRChange: (Float) -> Unit,
    onGChange: (Float) -> Unit,
    onBChange: (Float) -> Unit,
    onCommit: () -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    val swatchColor = Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), 1f)
    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth().testTag(testTagPrefix),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 36.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val swatchShape = MaterialTheme.shapes.extraSmall
                    Box(
                        modifier =
                        Modifier
                            .size(26.dp)
                            .clip(swatchShape)
                            .background(swatchColor)
                            .border(1.dp, cs.outlineVariant, swatchShape),
                    )
                    Text(
                        text = "R ${BuildStudioTextureLogic.channelTo255(
                            r,
                        )}  G ${BuildStudioTextureLogic.channelTo255(g)}  B ${BuildStudioTextureLogic.channelTo255(b)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_pbr_red),
                value = r.coerceIn(0f, 1f),
                onValueChange = onRChange,
                valueRange = 0f..1f,
                enabled = enabled,
                valueFormatter = { app.linkpoint.viewer.ui.components.LocaleFormatters.formatDecimal(it, decimals = 2) },
                onValueChangeFinished = onCommit,
                modifier = Modifier.testTag("${testTagPrefix}_r"),
            )
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_pbr_green),
                value = g.coerceIn(0f, 1f),
                onValueChange = onGChange,
                valueRange = 0f..1f,
                enabled = enabled,
                valueFormatter = { app.linkpoint.viewer.ui.components.LocaleFormatters.formatDecimal(it, decimals = 2) },
                onValueChangeFinished = onCommit,
                modifier = Modifier.testTag("${testTagPrefix}_g"),
            )
            ThemedLabeledSlider(
                label = stringResource(R.string.world_build_studio_pbr_blue),
                value = b.coerceIn(0f, 1f),
                onValueChange = onBChange,
                valueRange = 0f..1f,
                enabled = enabled,
                valueFormatter = { app.linkpoint.viewer.ui.components.LocaleFormatters.formatDecimal(it, decimals = 2) },
                onValueChangeFinished = onCommit,
                modifier = Modifier.testTag("${testTagPrefix}_b"),
            )
        }
    }
}

@Composable
private fun PbrTextureSlotRow(
    slotName: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    host: ViewerHost,
    inventoryState: InventoryState,
    onBrowse: (onPickedName: (String) -> Unit) -> Unit,
    onApply: () -> Unit,
    onClear: () -> Unit,
    testTagPrefix: String,
) {
    val cs = MaterialTheme.colorScheme
    var showManualUuid by remember(testTagPrefix) { mutableStateOf(false) }
    var pickedName by remember(testTagPrefix, value) { mutableStateOf<String?>(null) }
    var uuidError by remember(testTagPrefix, value) { mutableStateOf<String?>(null) }
    val invalidUuidMsg = stringResource(R.string.world_build_studio_invalid_uuid_error)

    val displayName =
        remember(inventoryState, value, pickedName) {
            pickedName
                ?: BuildStudioTextureLogic.resolveAssetDisplayName(
                    inventoryState,
                    BuildStudioTextureLogic.parseRequiredUuid(value),
                )
        }

    Surface(
        color = cs.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag(testTagPrefix),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = slotName,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.6f),
                )
                ThemedButton(
                    enabled = enabled,
                    onClick = { showManualUuid = !showManualUuid },
                    variant = ThemedButtonVariant.TEXT,
                    modifier =
                    Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_manual_toggle"),
                ) {
                    Text(
                        stringResource(
                            if (showManualUuid) {
                                R.string.world_build_studio_hide_uuid
                            } else {
                                R.string.world_build_studio_manual_uuid
                            },
                        ),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Image,
                    contentDescription = null,
                    tint = if (enabled) cs.primary else cs.onSurfaceVariant,
                )
                Text(
                    text =
                    displayName
                        ?: if (value.isBlank()) {
                            stringResource(R.string.world_build_studio_no_asset_selected)
                        } else {
                            stringResource(R.string.world_build_studio_custom_uuid)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) cs.onSurface else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("${testTagPrefix}_name"),
                )
                ThemedButton(
                    enabled = enabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        onBrowse { name ->
                            pickedName = name
                            uuidError = null
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("${testTagPrefix}_browse"),
                ) {
                    Text(stringResource(R.string.world_build_studio_browse))
                }
                ThemedIconButton(
                    enabled = enabled,
                    onClick = {
                        pickedName = null
                        uuidError = null
                        onClear()
                    },
                    modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("${testTagPrefix}_clear"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.world_build_studio_pbr_clear),
                        tint = if (enabled) cs.onSurfaceVariant else cs.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                }
            }

            if (showManualUuid || uuidError != null) {
                ThemedTextField(
                    value = value,
                    onValueChange = {
                        pickedName = null
                        uuidError = null
                        onValueChange(it)
                    },
                    label = { Text(label) },
                    enabled = enabled,
                    isError = uuidError != null,
                    errorMessage = uuidError,
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("${testTagPrefix}_input"),
                )
                ThemedButton(
                    enabled = enabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    onClick = {
                        if (BuildStudioTextureLogic.parseOptionalUuid(value).isFailure) {
                            uuidError = invalidUuidMsg
                        } else {
                            uuidError = null
                        }
                        onApply()
                    },
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${testTagPrefix}_apply"),
                ) {
                    Text(stringResource(R.string.world_build_studio_pbr_apply))
                }
            }
        }
    }
}
