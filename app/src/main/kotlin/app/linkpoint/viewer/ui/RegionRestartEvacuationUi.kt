package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.RegionRestartAlertParser
import app.linkpoint.core.model.RegionRestartState
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDropdownMenu
import app.linkpoint.viewer.ui.components.ThemedDropdownMenuItem
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointExpandableSemantics
import kotlinx.coroutines.delay
import java.util.UUID

/** Saved landmark entry selectable from the region restart evacuation sheet or Notification Center card. */
data class RegionRestartLandmarkOption(
    val itemId: UUID,
    val assetId: UUID,
    val name: String,
    val isFavorite: Boolean,
)

/**
 * Merges `favoriteLandmarks` (prioritized first) and `allLandmarks` into a deduplicated list of
 * teleportable landmark options, resolving inventory links via [inventory].
 */
internal fun buildRestartLandmarkOptions(
    favorites: List<InventoryItem>,
    allLandmarks: List<InventoryItem>,
    inventory: InventoryState,
    fallbackName: String,
): List<RegionRestartLandmarkOption> {
    val seenAssets = LinkedHashSet<UUID>()
    val seenItems = LinkedHashSet<UUID>()
    val result = ArrayList<RegionRestartLandmarkOption>(favorites.size + allLandmarks.size)

    fun addItem(item: InventoryItem, isFavorite: Boolean) {
        val resolvedAssetId = inventory.resolveItem(item).assetId ?: item.assetId ?: return
        if (resolvedAssetId == Messages.NULL_UUID) return
        if (!seenAssets.add(resolvedAssetId)) return
        if (!seenItems.add(item.id)) return
        val label = item.name.trim().ifEmpty { fallbackName }
        result += RegionRestartLandmarkOption(
            itemId = item.id,
            assetId = resolvedAssetId,
            name = label,
            isFavorite = isFavorite,
        )
    }

    for (fav in favorites) addItem(fav, isFavorite = true)
    for (lm in allLandmarks) addItem(lm, isFavorite = false)
    return result
}

/**
 * Ticks every 1 second while [restartAtMs] is in the future, returning remaining whole seconds
 * (clamped at `0L`), or `null` if [restartAtMs] is absent.
 */
@Composable
internal fun rememberRestartRemainingSeconds(
    restartAtMs: Long?,
    nowMsProvider: () -> Long = System::currentTimeMillis,
): Long? {
    fun computeRemaining(targetMs: Long?): Long? {
        if (targetMs == null) return null
        val diffMs = (targetMs - nowMsProvider()).coerceAtLeast(0L)
        return if (diffMs == 0L) 0L else (diffMs + 999L) / 1000L
    }

    var remaining by remember(restartAtMs) { mutableStateOf(computeRemaining(restartAtMs)) }

    LaunchedEffect(restartAtMs) {
        if (restartAtMs == null) {
            remaining = null
            return@LaunchedEffect
        }
        while (true) {
            val next = computeRemaining(restartAtMs) ?: 0L
            remaining = next
            if (next <= 0L) break
            delay(1_000L)
        }
    }

    return remaining
}

/**
 * High-contrast amber-bordered countdown box displaying tabular-numeral `MM:SS` remaining time.
 * Intentionally avoids `LiveRegionMode.Assertive` so TalkBack does not announce every 1-second tick.
 */
@Composable
internal fun RegionRestartCountdownBadge(
    remainingSeconds: Long,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    testTagName: String = "region_restart_countdown",
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val formatted = RegionRestartAlertParser.formatCountdown(remainingSeconds)
    val cd = stringResource(R.string.region_restart_countdown_cd, formatted)
    ThemedSurface(
        role = ThemedSurfaceRole.CARD,
        modifier = modifier
            .widthIn(min = if (compact) 76.dp else 88.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = cd
            }
            .testTag(testTagName),
        containerColor = cs.surfaceContainerHigh,
        border = BorderStroke(look.controlBorderWidth, cs.secondary),
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = if (compact) 10.dp else 12.dp,
                vertical = if (compact) 6.dp else 8.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = formatted,
                style = (if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall)
                    .copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = cs.secondary,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = stringResource(R.string.region_restart_remaining),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Saved landmark dropdown selector matching the approved Stitch dark Material 3 design with a
 * 48dp minimum touch target on both trigger and dropdown options.
 */
@Composable
internal fun RegionRestartLandmarkPicker(
    landmarks: List<RegionRestartLandmarkOption>,
    selectedLandmark: RegionRestartLandmarkOption?,
    onSelectLandmark: (RegionRestartLandmarkOption) -> Unit,
    modifier: Modifier = Modifier,
    selectorTestTag: String = "region_restart_landmark_selector",
    optionTagPrefix: String = "region_restart_landmark_option",
    showHelperCaption: Boolean = true,
) {
    if (landmarks.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val density = look.densityTokens
    val effectiveSelected = selectedLandmark ?: landmarks.first()
    var expanded by remember { mutableStateOf(false) }
    val selectorCd = stringResource(R.string.region_restart_landmark_selector_cd)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
    ) {
        Text(
            text = stringResource(R.string.region_restart_evacuate_landmark_label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = cs.onSurface,
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            ThemedSurface(
                role = ThemedSurfaceRole.TILE,
                shape = look.inputShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = "$selectorCd: ${effectiveSelected.name}"
                    }
                    .linkpointExpandableSemantics(
                        expanded = expanded,
                        role = Role.DropdownList,
                    )
                    .audioClickable(role = Role.DropdownList) { expanded = !expanded }
                    .testTag(selectorTestTag),
                containerColor = cs.surfaceContainerLowest,
                border = BorderStroke(look.controlBorderWidth, if (expanded) cs.primary else cs.outlineVariant),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Place,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = effectiveSelected.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            ThemedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(cs.surfaceContainerHigh),
            ) {
                landmarks.forEach { option ->
                    val isSelected = option.assetId == effectiveSelected.assetId
                    ThemedDropdownMenuItem(
                        selected = isSelected,
                        text = {
                            Text(
                                text = option.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isSelected) cs.primary else cs.onSurface,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Place,
                                contentDescription = null,
                                tint = if (isSelected) cs.primary else cs.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        onClick = {
                            onSelectLandmark(option)
                            expanded = false
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("${optionTagPrefix}_${option.assetId}"),
                    )
                }
            }
        }
        if (showHelperCaption) {
            Text(
                text = if (effectiveSelected.isFavorite) {
                    stringResource(R.string.region_restart_from_favorites)
                } else {
                    stringResource(R.string.region_restart_from_my_landmarks)
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }
    }
}

/**
 * Compact live countdown and landmark evacuation section embedded inside active region restart
 * cards in Notification Center so residents who closed the sheet can still evacuate.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotificationRegionRestartEvacuationSection(
    item: NotificationRecord,
    restartState: RegionRestartState?,
    landmarks: List<RegionRestartLandmarkOption>,
    isConnected: Boolean,
    onTeleportToLandmark: (RegionRestartLandmarkOption) -> Unit,
    onTeleportHome: () -> Unit,
    onStay: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    nowMsProvider: () -> Long = System::currentTimeMillis,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val remainingSeconds = rememberRestartRemainingSeconds(
        restartAtMs = restartState?.restartAtMs,
        nowMsProvider = nowMsProvider,
    )
    var selectedLandmarkId by remember(item.id) { mutableStateOf<UUID?>(null) }
    val selectedLandmark = remember(landmarks, selectedLandmarkId) {
        landmarks.firstOrNull { it.assetId == selectedLandmarkId } ?: landmarks.firstOrNull()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = density.rowVerticalPadding),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
    ) {
        if (remainingSeconds != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val regionLabel = restartState?.regionName?.takeIf { it.isNotBlank() }
                if (regionLabel != null) {
                    Text(
                        text = stringResource(R.string.region_restart_title_region, regionLabel),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                RegionRestartCountdownBadge(
                    remainingSeconds = remainingSeconds,
                    compact = true,
                    testTagName = "notif_region_restart_countdown",
                )
            }
        }

        if (landmarks.isNotEmpty() && selectedLandmark != null) {
            RegionRestartLandmarkPicker(
                landmarks = landmarks,
                selectedLandmark = selectedLandmark,
                onSelectLandmark = { selectedLandmarkId = it.assetId },
                selectorTestTag = "notif_region_restart_landmark_selector",
                optionTagPrefix = "notif_region_restart_landmark_option",
                showHelperCaption = false,
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            verticalArrangement = Arrangement.spacedBy(density.rowVerticalPadding),
        ) {
            if (selectedLandmark != null) {
                ThemedButton(
                    onClick = { onTeleportToLandmark(selectedLandmark) },
                    enabled = isConnected,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("notif_region_restart_teleport_landmark"),
                ) {
                    Text(stringResource(R.string.region_restart_teleport_landmark))
                }
            }
            ThemedButton(
                onClick = onTeleportHome,
                enabled = isConnected,
                variant = if (selectedLandmark != null) ThemedButtonVariant.OUTLINED else ThemedButtonVariant.PRIMARY,
                selected = selectedLandmark == null,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("notif_region_restart_teleport_home"),
            ) {
                Text(stringResource(R.string.region_restart_teleport_home))
            }
            ThemedButton(
                onClick = onStay,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("notif_region_restart_stay"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.region_restart_stay))
            }
            ThemedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("notif_region_restart_dismiss"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.region_restart_dismiss))
            }
        }
    }
}
