package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.WearableCategory
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.ui.components.ThemedHudChip
import java.util.UUID

@Composable
internal fun BomChannelInspectorCard(diag: BomChannelDiagnostic) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerHigh.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = diag.spec.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (diag.isHiddenClassic) "Mesh BoM Active (Classic Hidden)" else "No BoM Mesh Bound",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (diag.isHiddenClassic) cs.primary else cs.onSurfaceVariant,
                )
            }
            Text(
                text = diag.resolvedTextureId?.let { "Baked texture: ${it.toString().take(8)}…" }
                    ?: "Baked texture: Pending / Classic fallback",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            val stackText = if (diag.contributingLayers.isEmpty()) {
                "Composite stack: None"
            } else {
                "Composite (Skin -> Top): " + diag.contributingLayers.joinToString(" -> ") { layer ->
                    layer.name.ifBlank { layer.wearableType.label }
                }
            }
            Text(
                text = stackText,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurface,
            )
        }
    }
}

@Composable
internal fun WearableSlotStackCard(
    stack: WearableSlotStack,
    onAddLayer: () -> Unit,
    onClearSlot: () -> Unit,
    onMoveLayer: (UUID, Int) -> Unit,
    onRemoveLayer: (WornWearable) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val slot = stack.wearableType
    val categoryAccent = when (slot.category) {
        WearableCategory.BOM_COMPOSITE -> cs.primary
        WearableCategory.CLOTHING -> cs.secondary
        WearableCategory.BODY_PART -> cs.tertiary
    }
    val channelCaption = when {
        slot.isBodyPart && stack.targetBakeLabels.isEmpty() -> "Required base body part"
        stack.targetBakeLabels.isEmpty() -> slot.category.label
        else -> "${slot.category.label} · Bakes: ${stack.targetBakeLabels.joinToString(", ")}"
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = slot.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = categoryAccent.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = if (stack.layers.size > 1) "${stack.layers.size} layers" else "1 layer",
                                style = MaterialTheme.typography.labelSmall,
                                color = categoryAccent,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        text = channelCaption,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (stack.allowsStacking && stack.layers.size > 1) {
                    IconButton(
                        onClick = onClearSlot,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("bom_clear_slot_${slot.rlvaName}"),
                    ) {
                        Icon(
                            Icons.Filled.DeleteSweep,
                            contentDescription = "Clear all ${slot.label} layers",
                            tint = cs.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                ThemedHudChip(
                    label = if (stack.allowsStacking) "Layer" else "Swap",
                    icon = Icons.Filled.Add,
                    onClick = onAddLayer,
                    modifier = Modifier.testTag("bom_add_slot_${slot.rlvaName}"),
                )
            }

            stack.layers.forEachIndexed { idx, layer ->
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = cs.surfaceContainer,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = cs.surfaceContainerHighest,
                        ) {
                            Text(
                                text = BomLayerManagerLogic.layerOrderBadge(idx, stack.layers.size),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        }
                        Text(
                            text = layer.name.ifBlank { slot.label },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        )
                        if (stack.allowsStacking && stack.layers.size > 1) {
                            IconButton(
                                onClick = { onMoveLayer(layer.itemId, -1) },
                                enabled = idx > 0,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("bom_layer_down_${layer.itemId}"),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowDownward,
                                    contentDescription = "Move ${layer.name} down toward base",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { onMoveLayer(layer.itemId, 1) },
                                enabled = idx < stack.layers.lastIndex,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("bom_layer_up_${layer.itemId}"),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowUpward,
                                    contentDescription = "Move ${layer.name} up toward top",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (!layer.isMandatoryBodyPart) {
                            IconButton(
                                onClick = { onRemoveLayer(layer) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("bom_layer_remove_${layer.itemId}"),
                            ) {
                                Icon(
                                    Icons.Filled.RemoveCircleOutline,
                                    contentDescription = "Take off ${layer.name}",
                                    tint = cs.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AttachmentSummaryRow(
    summary: WornAttachmentSummary,
    onDetach: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val subtitle = buildString {
        append(if (summary.isHud) "${summary.attachmentPointLabel} · HUD" else summary.attachmentPointLabel)
        if (summary.bomChannelsBound.isNotEmpty()) {
            append(" · BoM: ")
            append(summary.bomChannelsBound.joinToString(", "))
        }
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (summary.bomChannelsBound.isNotEmpty()) cs.primary else cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (summary.detachItemId != null) {
                ThemedHudChip(
                    label = "Detach",
                    icon = Icons.Filled.RemoveCircleOutline,
                    onClick = onDetach,
                    modifier = Modifier.testTag("bom_detach_${summary.detachItemId}"),
                )
            }
        }
    }
}
