package app.linkpoint.viewer.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlipToFront
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedSwitch
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.world.HudOption
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Formats read-only HUD layout size metadata from [HudOption.widthMeters] and [HudOption.heightMeters].
 * Returns pixel dimensions when [viewportHeightPx] > 0, viewport percentage otherwise, or `null` when
 * dimensions are unavailable (per FAKE_DATA_POLICY).
 */
internal fun formatHudSizeMetadata(
    option: HudOption,
    viewportHeightPx: Int,
    scaleFactor: Float = 1f,
): String? {
    val widthM = option.widthMeters?.takeIf { it.isFinite() && it > 0f } ?: return null
    val heightM = option.heightMeters?.takeIf { it.isFinite() && it > 0f } ?: return null
    val safeScale = scaleFactor.takeIf { it.isFinite() && it > 0f } ?: 1f
    return if (viewportHeightPx > 0) {
        val wPx = (widthM * safeScale * viewportHeightPx).roundToInt().coerceAtLeast(1)
        val hPx = (heightM * safeScale * viewportHeightPx).roundToInt().coerceAtLeast(1)
        "$wPx×$hPx px"
    } else {
        val wPct = (widthM * safeScale * 100f).roundToInt().coerceAtLeast(1)
        val hPct = (heightM * safeScale * 100f).roundToInt().coerceAtLeast(1)
        "$wPct% × $hPct%"
    }
}

private fun hudIdentityKey(option: HudOption): String = option.attachItemId?.toString()
    ?: option.fullId?.toString()
    ?: "local:${option.localId}"

/** Records a HUD detached during the current session, deduplicated by item/object identity. */
internal fun recordDetachedHud(
    detached: List<HudOption>,
    option: HudOption,
): List<HudOption> {
    val key = hudIdentityKey(option)
    return listOf(option) + detached.filterNot { hudIdentityKey(it) == key }
}

/** Removes any detached HUD entry that has since been re-attached and appears in [worn]. */
internal fun reconcileDetachedSessionHuds(
    detached: List<HudOption>,
    worn: List<HudOption>,
): List<HudOption> {
    if (detached.isEmpty() || worn.isEmpty()) return detached
    val wornAttachIds = worn.mapNotNull { it.attachItemId }.toHashSet()
    val wornFullIds = worn.mapNotNull { it.fullId }.toHashSet()
    val wornLocalIds = worn.map { it.localId }.toHashSet()
    return detached.filterNot { item ->
        (item.attachItemId != null && item.attachItemId in wornAttachIds) ||
            (item.fullId != null && item.fullId in wornFullIds) ||
            item.localId in wornLocalIds
    }
}

/** Per-item re-attach eligibility for a detached HUD entry. */
internal enum class HudReattachAvailability {
    Available,
    NotInInventory,
    InTrash,
}

/**
 * Evaluates whether a detached [HudOption] can be re-attached from [inventoryState],
 * distinguishing missing inventory items from items (or `AT_LINK` targets) in Trash.
 */
internal fun resolveHudReattachAvailability(
    option: HudOption,
    inventoryState: InventoryState,
): HudReattachAvailability {
    val itemId = option.attachItemId ?: return HudReattachAvailability.NotInInventory
    val item = inventoryState.findItem(itemId) ?: return HudReattachAvailability.NotInInventory
    return if (inventoryState.isItemOrTargetInTrash(item)) {
        HudReattachAvailability.InTrash
    } else {
        HudReattachAvailability.Available
    }
}

/**
 * Formats a non-success [OutfitActionResult] from HUD detach or re-attach actions using the shared
 * localized [InventoryActionLogic.formatOutfitActionResult] formatter, or returns `null` on success.
 */
internal fun formatHudOutfitActionError(
    context: Context,
    result: OutfitActionResult,
): String? = if (result is OutfitActionResult.Success) {
    null
} else {
    InventoryActionLogic.formatOutfitActionResult(context, result) { "" }
}

/**
 * Structured worn HUD management bottom sheet modeled on PR #225 `WornHudPanel.jsx`.
 * Provides bulk visibility/layout actions, per-HUD visibility switches with attachment slot and
 * size metadata, dedicated `Adjust` and error-styled `Detach` buttons, and a session `DETACHED`
 * section with one-tap `Re-attach`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WornHudPanel(
    wornHuds: List<HudOption>,
    visibleHudIds: List<Long>,
    detachedHuds: List<HudOption>,
    viewportHeightPx: Int,
    hudScaleFor: (Long) -> Float,
    canReattach: (HudOption) -> Boolean,
    hasSharedMedia: (HudOption) -> Boolean,
    statusMessage: String?,
    statusIsError: Boolean,
    onShowAll: () -> Unit,
    onHideAll: () -> Unit,
    onOpenScaleAndPadding: () -> Unit,
    onToggleHudVisibility: (HudOption) -> Unit,
    onOpenHudMedia: (HudOption) -> Unit,
    onAdjustHud: (HudOption) -> Unit,
    onDetachHud: (HudOption) -> Unit,
    onReattachHud: (HudOption) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onBringHudToFront: (HudOption) -> Unit = {},
    canShowHuds: Boolean = true,
    canTouchHud: (HudOption) -> Boolean = { true },
    rlvaRestrictionNotice: String? = null,
    canMutateAttachments: Boolean = true,
    mutationBlockedNotice: String? = null,
    reattachAvailability: (HudOption) -> HudReattachAvailability = { option ->
        if (canReattach(option)) HudReattachAvailability.Available else HudReattachAvailability.NotInInventory
    },
    showAllTestTag: String = "world_hud_show_all",
    hideAllTestTag: String = "world_hud_hide_all",
) {
    val cs = MaterialTheme.colorScheme
    ThemedToolPanel(
        title = stringResource(R.string.world_hud_panel_title),
        accentColor = cs.primary,
        onClose = onClose,
        closeTestTag = "world_hud_panel_close",
        closeContentDescription = stringResource(R.string.world_hud_panel_close_cd),
        scrollableBody = true,
        embeddedInSheet = true,
        modifier = modifier
            .fillMaxWidth()
            .testTag("world_worn_hud_panel"),
    ) {
        if (!rlvaRestrictionNotice.isNullOrBlank()) {
            Text(
                text = rlvaRestrictionNotice,
                style = MaterialTheme.typography.labelMedium,
                color = cs.tertiary,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("world_hud_rlva_notice"),
            )
        }
        if (!mutationBlockedNotice.isNullOrBlank()) {
            Text(
                text = mutationBlockedNotice,
                style = MaterialTheme.typography.labelMedium,
                color = cs.tertiary,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("world_hud_mutation_blocked_notice"),
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = onShowAll,
                enabled = canShowHuds && wornHuds.isNotEmpty(),
                variant = ThemedButtonVariant.TONAL,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(showAllTestTag),
            ) {
                Icon(Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_hud_show_all))
            }
            ThemedButton(
                onClick = onHideAll,
                enabled = canShowHuds && wornHuds.isNotEmpty(),
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(hideAllTestTag),
            ) {
                Icon(Icons.Filled.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_hud_hide_all))
            }
            ThemedButton(
                onClick = onOpenScaleAndPadding,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("world_hud_open_layout_settings"),
            ) {
                Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.world_hud_menu_scale_padding))
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.labelMedium,
                color = if (statusIsError) cs.error else cs.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus()
                    .testTag("world_hud_panel_status"),
            )
        }

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

        Text(
            text = "${stringResource(R.string.world_hud_attached_section)} (${wornHuds.size})",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("world_hud_attached_section"),
        )

        if (wornHuds.isEmpty()) {
            Text(
                text = stringResource(R.string.world_hud_empty_attached),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("world_hud_empty_attached"),
            )
        } else {
            val effectiveVisibleIds = if (canShowHuds) visibleHudIds else emptyList()
            val frontHudId = effectiveVisibleIds.lastOrNull()
            val hasMultipleVisibleHuds = effectiveVisibleIds.size > 1
            val frontBadgeLabel = stringResource(R.string.world_hud_front_badge)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in wornHuds) {
                    val isShown = canShowHuds && option.localId in visibleHudIds
                    val isFrontHud = isShown && hasMultipleVisibleHuds && option.localId == frontHudId
                    val showBringToFront = isShown && hasMultipleVisibleHuds && option.localId != frontHudId
                    val statusLabel = stringResource(
                        if (isShown) R.string.world_hud_shown_badge else R.string.world_hud_hidden_badge,
                    )
                    val toggleCd = stringResource(R.string.world_hud_toggle_cd, option.label)
                    val bringToFrontCd = stringResource(R.string.world_hud_action_front_cd, option.label)
                    val sizeText = formatHudSizeMetadata(
                        option = option,
                        viewportHeightPx = viewportHeightPx,
                        scaleFactor = hudScaleFor(option.localId),
                    )
                    val metaText = listOfNotNull(
                        statusLabel,
                        if (isFrontHud) frontBadgeLabel else null,
                        option.pointName,
                        sizeText,
                    ).joinToString(" · ")

                    ThemedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("world_hud_row_${option.localId}"),
                        contentPadding = PaddingValues(0.dp),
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
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ThemedSwitch(
                                    checked = isShown,
                                    onCheckedChange = { onToggleHudVisibility(option) },
                                    enabled = canShowHuds,
                                    modifier = Modifier
                                        .semantics {
                                            contentDescription = toggleCd
                                            stateDescription = statusLabel
                                        }
                                        .testTag("world_hud_toggle_${option.localId}"),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = option.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = metaText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("world_hud_meta_${option.localId}"),
                                    )
                                }
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (showBringToFront) {
                                    ThemedButton(
                                        onClick = { onBringHudToFront(option) },
                                        enabled = canShowHuds,
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .semantics {
                                                contentDescription = bringToFrontCd
                                            }
                                            .testTag("world_hud_front_${option.localId}"),
                                    ) {
                                        Icon(
                                            Icons.Filled.FlipToFront,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.world_hud_action_front))
                                    }
                                }
                                if (hasSharedMedia(option)) {
                                    ThemedButton(
                                        onClick = { onOpenHudMedia(option) },
                                        enabled = canShowHuds && canTouchHud(option),
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("world_hud_media_${option.localId}"),
                                    ) {
                                        Icon(
                                            Icons.Filled.OndemandVideo,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.world_shared_media_chip_label))
                                    }
                                }
                                ThemedButton(
                                    onClick = { onAdjustHud(option) },
                                    enabled = canShowHuds,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("world_hud_adjust_${option.localId}"),
                                ) {
                                    Icon(
                                        Icons.Filled.OpenWith,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.world_hud_action_adjust))
                                }
                                ThemedButton(
                                    onClick = { onDetachHud(option) },
                                    enabled = canMutateAttachments,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("world_hud_detach_${option.localId}"),
                                ) {
                                    Icon(
                                        Icons.Filled.RemoveCircleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.world_hud_action_detach))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (detachedHuds.isNotEmpty()) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            Text(
                text = "${stringResource(R.string.world_hud_detached_section).uppercase(Locale.getDefault())} (${detachedHuds.size})",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("world_hud_detached_section"),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in detachedHuds) {
                    val availability = reattachAvailability(option)
                    val reattachEnabled = canMutateAttachments && availability == HudReattachAvailability.Available
                    val unavailableReason = when (availability) {
                        HudReattachAvailability.Available -> null
                        HudReattachAvailability.NotInInventory -> stringResource(R.string.world_hud_reattach_unavailable)
                        HudReattachAvailability.InTrash -> stringResource(R.string.core_notice_item_in_trash_attach, option.label)
                    }
                    ThemedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("world_hud_detached_row_${option.localId}"),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = option.pointName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (unavailableReason != null) {
                                    Text(
                                        text = unavailableReason,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.testTag("world_hud_reattach_unavailable_${option.localId}"),
                                    )
                                }
                            }
                            ThemedButton(
                                onClick = { onReattachHud(option) },
                                enabled = reattachEnabled,
                                variant = ThemedButtonVariant.TONAL,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("world_hud_reattach_${option.localId}"),
                            ) {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.world_hud_action_reattach))
                            }
                        }
                    }
                }
            }
        }
    }
}
