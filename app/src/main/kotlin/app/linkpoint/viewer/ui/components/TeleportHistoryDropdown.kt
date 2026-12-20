package app.linkpoint.viewer.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryFilter
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.LocalLinkpointMotion
import app.linkpoint.viewer.theme.opaqueContainerColors

internal fun formatRecentTeleportAge(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return ""
    val deltaMs = (nowMs - timestampMs).coerceAtLeast(0L)
    val mins = deltaMs / 60_000L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        mins < 1L -> "Just now"
        mins < 60L -> "${mins}m ago"
        hours < 24L -> "${hours}h ago"
        else -> "${days}d ago"
    }
}

/**
 * Searchable dropdown history of recent teleport locations, styled natively with
 * [MaterialTheme.colorScheme] for both the World Tools drawer and the cross-region teleport banner.
 */
@Composable
fun SearchableTeleportHistoryDropdown(
    entries: List<TeleportHistoryEntry>,
    onSelectEntry: (TeleportHistoryEntry) -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    showTrigger: Boolean = true,
    onClearHistory: (() -> Unit)? = null,
    triggerTag: String = "teleport_history_dropdown_trigger",
    panelTag: String = "teleport_history_dropdown_panel",
    searchTag: String = "teleport_history_search_input",
    itemTagPrefix: String = "teleport_history_item",
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo> = emptyMap(),
    mapBlocksFetchedAtMs: Long = 0L,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val reducedMotion = rememberReducedMotionEnabled()
    val themeMotion = LocalLinkpointMotion.current
    val effectiveMotion = if (reducedMotion && !themeMotion.isMotionCollapsed) {
        themeMotion.collapsed()
    } else {
        themeMotion
    }
    var internalExpanded by rememberSaveable { mutableStateOf(false) }
    val isExpanded = expanded ?: internalExpanded
    val setExpanded: (Boolean) -> Unit = { next ->
        if (expanded == null) internalExpanded = next
        onExpandedChange?.invoke(next)
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredEntries = remember(entries, searchQuery) {
        TeleportHistoryFilter.filter(entries, searchQuery)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showTrigger) {
            val chevronRotation by animateFloatAsState(
                targetValue = if (isExpanded) 180f else 0f,
                animationSpec = if (effectiveMotion.isMotionCollapsed) snap() else effectiveMotion.toggleSlideSpec(),
                label = "teleportHistoryChevron",
            )
            val expandedColors = cs.opaqueContainerColors(ContainerTone.PRIMARY)
            ThemedClickableSurface(
                onClick = { setExpanded(!isExpanded) },
                shape = look.cardShape,
                color = if (isExpanded) expandedColors.container else cs.surfaceContainerHigh.copy(alpha = 0.78f),
                contentColor = if (isExpanded) expandedColors.content else cs.onSurface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isExpanded) cs.primary.copy(alpha = 0.65f) else cs.outlineVariant.copy(alpha = 0.65f),
                ),
                modifier = run {
                    val triggerCd = if (isExpanded) {
                        stringResource(R.string.world_teleport_history_collapse_cd)
                    } else {
                        pluralStringResource(
                            R.plurals.world_teleport_history_open_cd,
                            entries.size,
                            entries.size,
                        )
                    }
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics {
                            contentDescription = triggerCd
                        }
                        .testTag(triggerTag)
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        tint = if (isExpanded) expandedColors.content else cs.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.shell_teleport_history_dropd_recent_teleports),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (entries.isEmpty()) {
                                stringResource(R.string.world_teleport_history_empty)
                            } else {
                                pluralStringResource(
                                    R.plurals.world_teleport_history_recent_summary,
                                    entries.size,
                                    entries.size,
                                    entries.first().displayLabel,
                                )
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(chevronRotation),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = if (effectiveMotion.isMotionCollapsed) EnterTransition.None else effectiveMotion.expandEnterTransition(),
            exit = if (effectiveMotion.isMotionCollapsed) ExitTransition.None else effectiveMotion.shrinkExitTransition(),
            label = "teleport_history_dropdown_body",
        ) {
            Surface(
                shape = look.cardShape,
                color = cs.surfaceContainerLow,
                contentColor = cs.onSurface,
                tonalElevation = 2.dp,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(panelTag),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ThemedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .weight(1f)
                                .testTag(searchTag),
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.shell_teleport_history_dropd_search_region_or_coords),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    ThemedIconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("${searchTag}_clear"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Clear,
                                            contentDescription = stringResource(R.string.world_tp_history_clear_search_cd),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                        )
                        if (onClearHistory != null && entries.isNotEmpty()) {
                            ThemedIconButton(
                                onClick = onClearHistory,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("teleport_history_clear_all"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteSweep,
                                    contentDescription = stringResource(R.string.world_tp_history_clear_recent_cd),
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (!showTrigger) {
                            ThemedIconButton(
                                onClick = { setExpanded(false) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("teleport_history_close"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.world_tp_history_close_recent_cd),
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    when {
                        entries.isEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Place,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                Text(
                                    text = stringResource(R.string.shell_teleport_history_dropd_no_recent_teleport_locations_yet),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.shell_teleport_history_dropd_regions_you_teleport_from_or),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }

                        filteredEntries.isEmpty() -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp, horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SearchOff,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.shell_teleport_history_dropd_no_locations_match, searchQuery),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                ThemedButton(
                                    onClick = { searchQuery = "" },
                                    variant = ThemedButtonVariant.TEXT,
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                ) {
                                    Text(stringResource(R.string.shell_teleport_history_dropd_show_all, entries.size))
                                }
                            }
                        }

                        else -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 216.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                filteredEntries.forEachIndexed { idx, entry ->
                                    if (idx > 0) {
                                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                                    }
                                    val ageLabel = formatRecentTeleportAge(entry.timestampMs)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 48.dp)
                                            .audioClickable(role = Role.Button) {
                                                searchQuery = ""
                                                setExpanded(false)
                                                onSelectEntry(entry)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 8.dp)
                                            .testTag("${itemTagPrefix}_$idx"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Place,
                                            contentDescription = null,
                                            tint = cs.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = entry.regionName,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (ageLabel.isNotEmpty()) {
                                                    "${entry.coordinatesLabel} · $ageLabel"
                                                } else {
                                                    entry.coordinatesLabel
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        RegionHealthBadge(
                                            block = mapBlocks[entry.gridX to entry.gridY],
                                            fetchedAtMs = mapBlocksFetchedAtMs,
                                            testTag = "teleport_region_health_badge",
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.NorthEast,
                                            contentDescription = stringResource(R.string.world_tp_history_teleport_to_cd, entry.displayLabel),
                                            tint = cs.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
