package app.linkpoint.viewer.ui

import android.content.res.Resources
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AlignHorizontalLeft
import androidx.compose.material.icons.automirrored.filled.AlignHorizontalRight
import androidx.compose.material.icons.filled.AlignHorizontalCenter
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ObjectInspectInfo
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AlignAxis
import app.linkpoint.core.scene.AlignEdge
import app.linkpoint.core.scene.AlignMode
import app.linkpoint.core.scene.PrimAlignSolver
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioSelectable
import java.util.UUID

/** Atomic multi-object position change recorded for one-tap batch Undo / Redo. */
data class BuildBatchPositionTransition(
    val label: String,
    val beforePositions: Map<Long, Vec3>,
    val afterPositions: Map<Long, Vec3>,
)

/**
 * Bounded pure-Kotlin undo/redo stack for multi-object batch position edits (e.g. Build Studio Align).
 * Stores explicit before/after root position maps per transition so changing selections across
 * multiple alignments never corrupts unrelated objects.
 */
class BuildBatchPositionHistory(
    private val maxCapacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(maxCapacity >= 1) { "maxCapacity must be >= 1, was $maxCapacity" }
    }

    private val entries = ArrayDeque<BuildBatchPositionTransition>(maxCapacity)
    private var cursor: Int = -1

    val canUndo: Boolean
        get() = cursor >= 0

    val canRedo: Boolean
        get() = cursor + 1 < entries.size

    val current: BuildBatchPositionTransition?
        get() = entries.getOrNull(cursor)

    val nextRedo: BuildBatchPositionTransition?
        get() = entries.getOrNull(cursor + 1)

    fun record(transition: BuildBatchPositionTransition) {
        if (transition.afterPositions.isEmpty() || transition.beforePositions == transition.afterPositions) {
            return
        }
        while (entries.size - 1 > cursor) {
            val _ = entries.removeLast()
        }
        entries.addLast(transition)
        cursor = entries.size - 1
        while (entries.size > maxCapacity) {
            val _ = entries.removeFirst()
            cursor = (cursor - 1).coerceAtLeast(0)
        }
    }

    fun undo(): BuildBatchPositionTransition? {
        if (!canUndo) return null
        val transition = entries[cursor]
        cursor -= 1
        return transition
    }

    fun redo(): BuildBatchPositionTransition? {
        if (!canRedo) return null
        cursor += 1
        return entries[cursor]
    }

    companion object {
        const val DEFAULT_CAPACITY = 50
    }
}

@Composable
internal fun BuildStudioAlignTab(
    promotedRoots: List<SimObject>,
    anchorRootId: Long?,
    isConnected: Boolean,
    onExecuteAlign: (mode: AlignMode, axis: AlignAxis, edge: AlignEdge, anchorToRoot: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var selectedMode by rememberSaveable { mutableStateOf(AlignMode.FLUSH) }
    var selectedAxis by rememberSaveable { mutableStateOf(AlignAxis.X) }
    var lastEdge by rememberSaveable { mutableStateOf(AlignEdge.MAX) }
    var anchorToRoot by rememberSaveable { mutableStateOf(false) }

    val hasMultipleLinksets = promotedRoots.size >= 2
    val canDistribute = promotedRoots.size >= 3
    val canExecuteEdgeAction = isConnected && hasMultipleLinksets
    val canExecuteDistribute = isConnected && canDistribute

    val density = LocalLinkpointLook.current.densityTokens
    Column(
        modifier = modifier.fillMaxWidth().testTag("build_align_tab"),
        verticalArrangement = Arrangement.spacedBy(density.sectionSpacing),
    ) {
        if (!hasMultipleLinksets) {
            Surface(
                color = cs.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth().testTag("build_align_single_guidance"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = density.cardPadding, vertical = density.rowVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = cs.primary,
                    )
                    Text(
                        text = stringResource(R.string.world_build_align_select_two_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else if (selectedMode == AlignMode.DISTRIBUTE && !canDistribute) {
            Surface(
                color = cs.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth().testTag("build_align_distribute_hint"),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = density.cardPadding, vertical = density.rowVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = cs.primary,
                    )
                    Text(
                        text = stringResource(R.string.world_build_align_select_three_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 1. Alignment Mode
        Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing)) {
            ThemedSectionTitle(stringResource(R.string.world_build_align_mode_section))
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                AlignModeChip(
                    label = stringResource(R.string.world_build_align_mode_flush),
                    selected = selectedMode == AlignMode.FLUSH,
                    onClick = { selectedMode = AlignMode.FLUSH },
                    modifier = Modifier.weight(1f).testTag("build_align_mode_flush"),
                )
                AlignModeChip(
                    label = stringResource(R.string.world_build_align_mode_stack),
                    selected = selectedMode == AlignMode.STACK,
                    onClick = { selectedMode = AlignMode.STACK },
                    modifier = Modifier.weight(1f).testTag("build_align_mode_stack"),
                )
                AlignModeChip(
                    label = stringResource(R.string.world_build_align_mode_distribute),
                    selected = selectedMode == AlignMode.DISTRIBUTE,
                    onClick = { selectedMode = AlignMode.DISTRIBUTE },
                    modifier = Modifier.weight(1f).testTag("build_align_mode_distribute"),
                )
            }
        }

        // 2. World Axis
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedSectionTitle(stringResource(R.string.world_build_align_axis_section))
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AlignAxisButton(
                    label = "X",
                    dotColor = cs.error,
                    selected = selectedAxis == AlignAxis.X,
                    onClick = { selectedAxis = AlignAxis.X },
                    modifier = Modifier.weight(1f).testTag("build_align_axis_x"),
                )
                AlignAxisButton(
                    label = "Y",
                    dotColor = cs.primary,
                    selected = selectedAxis == AlignAxis.Y,
                    onClick = { selectedAxis = AlignAxis.Y },
                    modifier = Modifier.weight(1f).testTag("build_align_axis_y"),
                )
                AlignAxisButton(
                    label = "Z",
                    dotColor = cs.tertiary,
                    selected = selectedAxis == AlignAxis.Z,
                    onClick = { selectedAxis = AlignAxis.Z },
                    modifier = Modifier.weight(1f).testTag("build_align_axis_z"),
                )
            }
        }

        // 3. Align Edge or Distribute Action
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemedSectionTitle(
                stringResource(
                    if (selectedMode == AlignMode.DISTRIBUTE) {
                        R.string.world_build_align_distribute_section
                    } else {
                        R.string.world_build_align_edge_section
                    },
                ),
            )
            if (selectedMode == AlignMode.DISTRIBUTE) {
                ThemedButton(
                    enabled = canExecuteDistribute,
                    onClick = {
                        onExecuteAlign(AlignMode.DISTRIBUTE, selectedAxis, AlignEdge.CENTER, false)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .testTag("build_align_distribute_apply"),
                ) {
                    Text(stringResource(R.string.world_build_align_distribute_action))
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AlignEdgeActionButton(
                        label = stringResource(R.string.world_build_align_edge_min),
                        icon = Icons.AutoMirrored.Filled.AlignHorizontalLeft,
                        highlighted = lastEdge == AlignEdge.MIN,
                        enabled = canExecuteEdgeAction,
                        onClick = {
                            lastEdge = AlignEdge.MIN
                            onExecuteAlign(selectedMode, selectedAxis, AlignEdge.MIN, anchorToRoot)
                        },
                        modifier = Modifier.weight(1f).testTag("build_align_edge_min"),
                    )
                    AlignEdgeActionButton(
                        label = stringResource(R.string.world_build_align_edge_center),
                        icon = Icons.Filled.AlignHorizontalCenter,
                        highlighted = lastEdge == AlignEdge.CENTER,
                        enabled = canExecuteEdgeAction,
                        onClick = {
                            lastEdge = AlignEdge.CENTER
                            onExecuteAlign(selectedMode, selectedAxis, AlignEdge.CENTER, anchorToRoot)
                        },
                        modifier = Modifier.weight(1f).testTag("build_align_edge_center"),
                    )
                    AlignEdgeActionButton(
                        label = stringResource(R.string.world_build_align_edge_max),
                        icon = Icons.AutoMirrored.Filled.AlignHorizontalRight,
                        highlighted = lastEdge == AlignEdge.MAX,
                        enabled = canExecuteEdgeAction,
                        onClick = {
                            lastEdge = AlignEdge.MAX
                            onExecuteAlign(selectedMode, selectedAxis, AlignEdge.MAX, anchorToRoot)
                        },
                        modifier = Modifier.weight(1f).testTag("build_align_edge_max"),
                    )
                }
            }
        }

        // 4. Anchor Switch Row
        Surface(
            color = cs.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ThemedSwitchRow(
                title = anchorRootId?.let { id ->
                    stringResource(R.string.world_build_align_anchor_to_root, id)
                } ?: stringResource(R.string.world_build_align_anchor_to_root_generic),
                checked = anchorToRoot,
                enabled = hasMultipleLinksets && selectedMode != AlignMode.DISTRIBUTE,
                onCheckedChange = { anchorToRoot = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .testTag("build_align_anchor_switch"),
            )
        }
    }
}

@Composable
private fun AlignModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val chipShape = LocalLinkpointLook.current.badgeShape
    val containerColor = if (selected) cs.primaryContainer.copy(alpha = 0.22f) else cs.surfaceContainerHigh
    val contentColor = if (selected) cs.primary else cs.onSurfaceVariant
    val borderColor = if (selected) cs.primaryContainer else cs.outlineVariant.copy(alpha = 0.35f)
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = chipShape,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(chipShape)
            .audioSelectable(
                selected = selected,
                role = Role.Tab,
                sound = UiInteractionSound.TAB_SWITCH,
                onClick = onClick,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AlignAxisButton(
    label: String,
    dotColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val borderColor = if (selected) dotColor else cs.outlineVariant.copy(alpha = 0.35f)
    val borderWidth = if (selected) 2.dp else 1.dp
    val contentColor = if (selected) cs.onSurface else cs.onSurfaceVariant
    Surface(
        color = cs.surfaceContainerHigh,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(borderWidth, borderColor),
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .audioSelectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AlignEdgeActionButton(
    label: String,
    icon: ImageVector,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor = when {
        !enabled -> cs.surfaceContainerHigh.copy(alpha = 0.45f)
        highlighted -> cs.primaryContainer
        else -> cs.surfaceContainerHigh
    }
    val contentColor = when {
        !enabled -> cs.onSurfaceVariant.copy(alpha = 0.45f)
        highlighted -> cs.onPrimaryContainer
        else -> cs.onSurfaceVariant
    }
    val border = if (highlighted && enabled) {
        null
    } else {
        BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f))
    }
    ThemedClickableSurface(
        onClick = onClick,
        enabled = enabled,
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        border = border,
        modifier = modifier
            .defaultMinSize(minHeight = 52.dp)
            .semantics { selected = highlighted && enabled },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (highlighted && enabled) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun executeBuildStudioAlign(
    session: ViewerSession,
    resources: Resources,
    effectiveSelectedIds: List<Long>,
    propsMap: Map<UUID, ObjectInspectInfo>,
    activeGroupId: UUID?,
    mode: AlignMode,
    axis: AlignAxis,
    edge: AlignEdge,
    anchorToRoot: Boolean,
    disconnectedMsg: String,
    batchPositionHistory: BuildBatchPositionHistory,
    onReject: () -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onBatchApplied: (Map<Long, Vec3>) -> Unit,
) {
    val result = PrimAlignSolver.solve(
        scene = session.scene,
        selectedLocalIds = effectiveSelectedIds,
        mode = mode,
        axis = axis,
        edge = edge,
        anchorToLastRoot = anchorToRoot,
        isMovable = { root ->
            val props = root.fullId?.let { propsMap[it] }
            val locked = ObjectPermissionsLogic.isObjectLocked(props?.ownerMask ?: 0L)
            val modifiable = ObjectPermissionsLogic.canModifyObject(
                props,
                session.selfId,
                activeGroupId,
            )
            !locked && modifiable
        },
    )
    if (result.moves.isEmpty()) {
        if (result.skippedLockedCount > 0 && result.eligibleLinksetCount == 0) {
            onReject()
            onStatus(
                resources.getQuantityString(
                    R.plurals.world_build_align_all_locked,
                    result.skippedLockedCount,
                    result.skippedLockedCount,
                ),
                true,
            )
        } else if (result.skippedLockedCount > 0) {
            onStatus(
                resources.getQuantityString(
                    R.plurals.world_build_align_already_aligned_with_skipped,
                    result.skippedLockedCount,
                    result.skippedLockedCount,
                ),
                false,
            )
        } else {
            onStatus(resources.getString(R.string.world_build_align_already_aligned), false)
        }
        return
    }
    val updates = result.moves.map { move ->
        Messages.ObjectTransformUpdate(
            localId = move.localId,
            position = move.targetPosition,
        )
    }
    if (!runConnectedSessionAction(
            session = session,
            disconnectedMessage = disconnectedMsg,
            onDisconnected = {
                onReject()
                onStatus(it, true)
            },
        ) {
            session.editObjectTransformsBatch(updates)
        }
    ) {
        return
    }
    val beforeMap = result.moves.associate { it.localId to it.previousPosition }
    val afterMap = result.moves.associate { it.localId to it.targetPosition }
    val axisDescriptor = formatAlignAxisDescriptor(resources, mode, axis, edge)
    batchPositionHistory.record(
        BuildBatchPositionTransition(
            label = axisDescriptor,
            beforePositions = beforeMap,
            afterPositions = afterMap,
        ),
    )
    onBatchApplied(afterMap)
    val message = formatAlignResultMessage(
        resources = resources,
        mode = mode,
        movedCount = result.moves.size,
        skippedCount = result.skippedLockedCount,
        axisDescriptor = axisDescriptor,
    )
    onStatus(message, false)
}

internal fun replayBuildStudioBatchHistory(
    isRedo: Boolean,
    isConnected: Boolean,
    session: ViewerSession,
    resources: Resources,
    disconnectedMsg: String,
    batchPositionHistory: BuildBatchPositionHistory,
    onReject: () -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onApplied: (Map<Long, Vec3>) -> Unit,
) {
    if (!isConnected) {
        onReject()
        onStatus(disconnectedMsg, true)
        return
    }
    val transition = (if (isRedo) batchPositionHistory.redo() else batchPositionHistory.undo()) ?: return
    val targetPositions = if (isRedo) transition.afterPositions else transition.beforePositions
    val updates = targetPositions.map { (id, pos) ->
        Messages.ObjectTransformUpdate(localId = id, position = pos)
    }
    if (runConnectedSessionAction(
            session = session,
            disconnectedMessage = disconnectedMsg,
            onDisconnected = {
                onReject()
                onStatus(it, true)
            },
        ) {
            session.editObjectTransformsBatch(updates)
        }
    ) {
        onApplied(targetPositions)
        val pluralRes = if (isRedo) {
            R.plurals.world_build_align_redo_applied
        } else {
            R.plurals.world_build_align_undo_applied
        }
        onStatus(resources.getQuantityString(pluralRes, updates.size, updates.size), false)
    } else {
        if (isRedo) {
            val _ = batchPositionHistory.undo()
        } else {
            val _ = batchPositionHistory.redo()
        }
    }
}

private fun formatAlignAxisDescriptor(
    resources: Resources,
    mode: AlignMode,
    axis: AlignAxis,
    edge: AlignEdge,
): String = when (mode) {
    AlignMode.DISTRIBUTE -> axis.name

    AlignMode.FLUSH, AlignMode.STACK -> {
        val sign = when (edge) {
            AlignEdge.MIN -> "-"
            AlignEdge.CENTER -> ""
            AlignEdge.MAX -> "+"
        }
        val edgeName = when (edge) {
            AlignEdge.MIN -> resources.getString(R.string.world_build_align_edge_min)
            AlignEdge.CENTER -> resources.getString(R.string.world_build_align_edge_center)
            AlignEdge.MAX -> resources.getString(R.string.world_build_align_edge_max)
        }
        "$sign${axis.name} $edgeName"
    }
}

internal data class BuildUndoRedoUiState(
    val canUndo: Boolean,
    val canRedo: Boolean,
    val preferBatchUndo: Boolean,
    val preferBatchRedo: Boolean,
    val undoContentDesc: String,
    val redoContentDesc: String,
)

internal fun resolveBuildUndoRedoUiState(
    resources: Resources,
    activeTab: BuildStudioTab,
    hasSelectedObject: Boolean,
    canUndoBuild: Boolean,
    canRedoBuild: Boolean,
    canUndoBatch: Boolean,
    canRedoBatch: Boolean,
    lastEditWasBatch: Boolean,
    nextUndoKindLabel: String?,
    nextRedoKindLabel: String?,
): BuildUndoRedoUiState {
    val preferBatchUndo = canUndoBatch && (activeTab == BuildStudioTab.ALIGN || lastEditWasBatch || !canUndoBuild)
    val preferBatchRedo = canRedoBatch && (activeTab == BuildStudioTab.ALIGN || lastEditWasBatch || !canRedoBuild)
    val alignLabel = resources.getString(R.string.world_build_align_edit_kind)
    val undoContentDesc = when {
        preferBatchUndo -> resources.getString(R.string.world_build_undo_kind_cd, alignLabel)
        nextUndoKindLabel != null -> resources.getString(R.string.world_build_undo_kind_cd, nextUndoKindLabel)
        else -> resources.getString(R.string.shell_undo_action)
    }
    val redoContentDesc = when {
        preferBatchRedo -> resources.getString(R.string.world_build_redo_kind_cd, alignLabel)
        nextRedoKindLabel != null -> resources.getString(R.string.world_build_redo_kind_cd, nextRedoKindLabel)
        else -> resources.getString(R.string.shell_redo_action)
    }
    return BuildUndoRedoUiState(
        canUndo = canUndoBatch || (hasSelectedObject && canUndoBuild),
        canRedo = canRedoBatch || (hasSelectedObject && canRedoBuild),
        preferBatchUndo = preferBatchUndo,
        preferBatchRedo = preferBatchRedo,
        undoContentDesc = undoContentDesc,
        redoContentDesc = redoContentDesc,
    )
}

internal fun resolveAlignAnchorRootId(
    promotedRoots: List<SimObject>,
    fallbackRootId: Long?,
): Long? = promotedRoots.lastOrNull()?.localId ?: fallbackRootId

private fun formatAlignResultMessage(
    resources: Resources,
    mode: AlignMode,
    movedCount: Int,
    skippedCount: Int,
    axisDescriptor: String,
): String = when (mode) {
    AlignMode.FLUSH -> if (skippedCount > 0) {
        resources.getQuantityString(
            R.plurals.world_build_align_result_flush_skipped,
            movedCount,
            movedCount,
            axisDescriptor,
            skippedCount,
        )
    } else {
        resources.getQuantityString(
            R.plurals.world_build_align_result_flush,
            movedCount,
            movedCount,
            axisDescriptor,
        )
    }

    AlignMode.STACK -> if (skippedCount > 0) {
        resources.getQuantityString(
            R.plurals.world_build_align_result_stack_skipped,
            movedCount,
            movedCount,
            axisDescriptor,
            skippedCount,
        )
    } else {
        resources.getQuantityString(
            R.plurals.world_build_align_result_stack,
            movedCount,
            movedCount,
            axisDescriptor,
        )
    }

    AlignMode.DISTRIBUTE -> if (skippedCount > 0) {
        resources.getQuantityString(
            R.plurals.world_build_align_result_distribute_skipped,
            movedCount,
            movedCount,
            axisDescriptor,
            skippedCount,
        )
    } else {
        resources.getQuantityString(
            R.plurals.world_build_align_result_distribute,
            movedCount,
            movedCount,
            axisDescriptor,
        )
    }
}
