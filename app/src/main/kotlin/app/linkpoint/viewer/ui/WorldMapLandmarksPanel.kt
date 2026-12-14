package app.linkpoint.viewer.ui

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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedTextField
import java.util.UUID

/** Pure filtering, sorting, and viewport pin projection logic for World Map Landmarks. */
internal object WorldMapLandmarksLogic {
    fun buildDisplayList(
        resolved: Map<UUID, ResolvedLandmark>,
        favorites: List<InventoryItem>,
        allLandmarks: List<InventoryItem>,
        inv: InventoryState,
    ): List<ResolvedLandmark> {
        val favIds = favorites.map { it.id }.toHashSet()
        val combined = LinkedHashMap<UUID, ResolvedLandmark>()
        for ((id, lm) in resolved) {
            combined[id] = if (id in favIds && !lm.isFavorite) lm.copy(isFavorite = true) else lm
        }
        for (item in favorites + allLandmarks) {
            if (item.id !in combined) {
                val assetId = inv.resolveItem(item).assetId ?: item.assetId
                combined[item.id] = ResolvedLandmark(
                    itemId = item.id,
                    assetId = assetId,
                    name = item.name,
                    description = item.description,
                    isFavorite = item.id in favIds,
                    status = ResolvedLandmark.Status.PENDING,
                )
            }
        }
        return combined.values.sortedWith(
            compareByDescending<ResolvedLandmark> { it.isFavorite }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        )
    }

    fun filterLandmarks(
        landmarks: List<ResolvedLandmark>,
        query: String,
        favoritesOnly: Boolean,
    ): List<ResolvedLandmark> {
        val q = query.trim()
        return landmarks.filter { lm ->
            (!favoritesOnly || lm.isFavorite) &&
                (
                    q.isEmpty() ||
                        lm.name.contains(q, ignoreCase = true) ||
                        lm.description.contains(q, ignoreCase = true) ||
                        (lm.regionName?.contains(q, ignoreCase = true) == true)
                    )
        }
    }

    /** Return resolved landmarks whose grid coordinates fall inside [bounds] for map pin rendering. */
    fun visibleLandmarkPins(
        landmarks: List<ResolvedLandmark>,
        bounds: GridBounds,
    ): List<ResolvedLandmark> = landmarks.filter { lm ->
        lm.status == ResolvedLandmark.Status.RESOLVED &&
            lm.gridX != null &&
            lm.gridY != null &&
            lm.gridX in bounds.minX..bounds.maxX &&
            lm.gridY in bounds.minY..bounds.maxY
    }
}

@Composable
internal fun WorldMapLandmarksPanel(
    landmarks: List<ResolvedLandmark>,
    onLocateLandmark: (ResolvedLandmark) -> Unit,
    onTeleportLandmark: (ResolvedLandmark) -> Unit,
    onRefreshLandmarks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }

    val filtered = remember(landmarks, filterQuery, favoritesOnly) {
        WorldMapLandmarksLogic.filterLandmarks(landmarks, filterQuery, favoritesOnly)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("world_map_landmarks_panel"),
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = { Text(stringResource(R.string.world_map_landmarks_filter)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("world_map_landmarks_filter_input"),
                )
                IconButton(
                    onClick = onRefreshLandmarks,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_map_landmarks_refresh_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.world_map_landmarks_refresh),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedChip(
                    selected = !favoritesOnly,
                    onClick = { favoritesOnly = false },
                    label = { Text(stringResource(R.string.world_map_landmarks_all)) },
                    modifier = Modifier.testTag("world_map_landmarks_filter_all"),
                )
                ThemedChip(
                    selected = favoritesOnly,
                    onClick = { favoritesOnly = true },
                    label = { Text(stringResource(R.string.world_map_landmarks_favorites)) },
                    leadingIcon = { Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("world_map_landmarks_filter_favorites"),
                )
            }

            when {
                landmarks.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.world_map_landmarks_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp).testTag("world_map_landmarks_empty"),
                    )
                }

                filtered.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.world_map_landmarks_empty_filtered, filterQuery),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }

                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        filtered.forEachIndexed { idx, lm ->
                            val subtitle = when (lm.status) {
                                ResolvedLandmark.Status.RESOLVED -> {
                                    val regionLabel = lm.regionName?.takeIf { it.isNotBlank() }
                                        ?: "Grid ${lm.gridX}, ${lm.gridY}"
                                    "$regionLabel (${lm.localX.toInt()}, ${lm.localY.toInt()}, ${lm.localZ.toInt()})"
                                }

                                ResolvedLandmark.Status.PENDING -> stringResource(R.string.world_map_landmarks_resolving)

                                ResolvedLandmark.Status.UNRESOLVED -> lm.regionName?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.world_map_landmarks_unresolved)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                                    .testTag("world_map_landmark_row_${lm.itemId}"),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (lm.isFavorite) {
                                        Icon(
                                            imageVector = Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = cs.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.LocationOn,
                                            contentDescription = null,
                                            tint = cs.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = lm.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ThemedButton(
                                        enabled = lm.status == ResolvedLandmark.Status.RESOLVED && lm.gridX != null && lm.gridY != null,
                                        onClick = { onLocateLandmark(lm) },
                                        variant = ThemedButtonVariant.TONAL,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 40.dp)
                                            .testTag("world_map_landmark_locate_${lm.itemId}"),
                                    ) {
                                        Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.world_map_landmarks_locate))
                                    }
                                    ThemedButton(
                                        enabled = (lm.assetId != null) || (lm.regionHandle != null),
                                        onClick = { onTeleportLandmark(lm) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 40.dp)
                                            .testTag("world_map_landmark_tp_${lm.itemId}"),
                                    ) {
                                        Icon(Icons.Filled.Bolt, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.world_map_landmarks_teleport))
                                    }
                                }
                            }
                            if (idx < filtered.lastIndex) {
                                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                            }
                        }
                    }
                }
            }
        }
    }
}
