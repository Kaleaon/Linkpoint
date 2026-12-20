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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.WearableCategory
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import java.util.UUID

@Composable
internal fun BomChannelInspectorCard(diag: BomChannelDiagnostic) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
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
                    text = stringResource(
                        if (diag.isHiddenClassic) {
                            R.string.bom_layer_channel_mesh_active
                        } else {
                            R.string.bom_layer_channel_no_mesh_bound
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (diag.isHiddenClassic) cs.primary else cs.onSurfaceVariant,
                )
            }
            Text(
                text = diag.resolvedTextureId?.let {
                    stringResource(R.string.bom_layer_channel_baked_texture, it.toString().take(8))
                } ?: stringResource(R.string.bom_layer_channel_baked_texture_pending),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            val stackText = if (diag.contributingLayers.isEmpty()) {
                stringResource(R.string.bom_layer_channel_composite_none)
            } else {
                stringResource(
                    R.string.bom_layer_channel_composite_stack,
                    diag.contributingLayers.joinToString(" ${LocaleFormatters.directionalArrow()} ") { layer ->
                        layer.name.ifBlank { context.getString(layer.wearableType.labelRes()) }
                    },
                )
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
    actionsEnabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val slot = stack.wearableType
    val categoryAccent = when (slot.category) {
        WearableCategory.BOM_COMPOSITE -> cs.primary
        WearableCategory.CLOTHING -> cs.secondary
        WearableCategory.BODY_PART -> cs.tertiary
    }
    val channelCaption = when {
        slot.isBodyPart && stack.targetBakeLabels.isEmpty() -> stringResource(R.string.bom_layer_slot_required_body_part)

        stack.targetBakeLabels.isEmpty() -> stringResource(slot.category.labelRes())

        else -> stringResource(
            R.string.bom_layer_slot_category_bakes,
            stringResource(slot.category.labelRes()),
            stack.targetBakeLabels.joinToString(", "),
        )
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
                            text = stringResource(slot.labelRes()),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = categoryAccent.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = pluralStringResource(R.plurals.bom_layer_count, stack.layers.size, stack.layers.size),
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
                    ThemedIconButton(
                        onClick = onClearSlot,
                        enabled = actionsEnabled,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("bom_clear_slot_${slot.rlvaName}"),
                    ) {
                        Icon(
                            Icons.Filled.DeleteSweep,
                            contentDescription = stringResource(R.string.bom_layer_clear_slot_cd, stringResource(slot.labelRes())),
                            tint = cs.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                ThemedHudChip(
                    label = stringResource(
                        if (stack.allowsStacking) R.string.bom_layer_action_layer else R.string.bom_layer_action_swap,
                    ),
                    icon = Icons.Filled.Add,
                    enabled = actionsEnabled,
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
                                text = when {
                                    stack.layers.size <= 1 -> stringResource(R.string.bom_layer_order_single)
                                    idx == 0 -> stringResource(R.string.bom_layer_order_base)
                                    idx == stack.layers.lastIndex -> stringResource(R.string.bom_layer_order_top, "#${idx + 1}")
                                    else -> "#${idx + 1}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            )
                        }
                        Text(
                            text = layer.name.ifBlank { stringResource(slot.labelRes()) },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        )
                        if (stack.allowsStacking && stack.layers.size > 1) {
                            ThemedIconButton(
                                onClick = { onMoveLayer(layer.itemId, -1) },
                                enabled = actionsEnabled && idx > 0,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("bom_layer_down_${layer.itemId}"),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowDownward,
                                    contentDescription = stringResource(R.string.bom_layer_move_down_cd, layer.name),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            ThemedIconButton(
                                onClick = { onMoveLayer(layer.itemId, 1) },
                                enabled = actionsEnabled && idx < stack.layers.lastIndex,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("bom_layer_up_${layer.itemId}"),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowUpward,
                                    contentDescription = stringResource(R.string.bom_layer_move_up_cd, layer.name),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (!layer.isMandatoryBodyPart) {
                            ThemedIconButton(
                                onClick = { onRemoveLayer(layer) },
                                enabled = actionsEnabled,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("bom_layer_remove_${layer.itemId}"),
                            ) {
                                Icon(
                                    Icons.Filled.RemoveCircleOutline,
                                    contentDescription = stringResource(R.string.bom_layer_take_off_cd, layer.name),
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
    detachEnabled: Boolean = true,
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
            if (summary.detachItemId != null || summary.localId != null) {
                val detachTagSuffix = summary.detachItemId?.toString() ?: summary.key
                ThemedHudChip(
                    label = stringResource(R.string.bom_layer_detach),
                    icon = Icons.Filled.RemoveCircleOutline,
                    enabled = detachEnabled,
                    onClick = onDetach,
                    modifier = Modifier.testTag("bom_detach_$detachTagSuffix"),
                )
            }
        }
    }
}
