package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.MapItemInfo
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedStatusBadge
import app.linkpoint.viewer.ui.components.audioClickable

/** Aggregated display snapshot for a simulator selected on the World Map. */
internal data class WorldMapSimInfoSnapshot(
    val regionName: String,
    val gridX: Int,
    val gridY: Int,
    val localX: Float,
    val localY: Float,
    val localZ: Float,
    val regionHandle: Long,
    val isCurrentRegion: Boolean,
    val isOnline: Boolean,
    val access: Int?,
    val maturityLabel: String,
    val residentCount: Int?,
    val waterHeightLabel: String,
    val regionFlags: List<String>,
    val agentDots: List<MapItemInfo>,
    val mapItems: List<MapItemInfo>,
)

/** Pure formatter/aggregator for World Map sim (region) information. */
internal object WorldMapSimInfoFormatter {
    fun buildSnapshot(
        selectedTarget: MapTapResult.OnlineRegion?,
        currentRegion: RegionInfo,
        agentLocalX: Float,
        agentLocalY: Float,
        agentLocalZ: Float,
        nearbyCount: Int,
        mapBlocks: Map<Pair<Int, Int>, MapBlockInfo>,
        mapItemsByRegion: Map<Long, Map<Int, List<MapItemInfo>>>,
        overlayLayers: WorldMapOverlayLayers = WorldMapOverlayLayers.DEFAULT,
    ): WorldMapSimInfoSnapshot {
        val gridX = selectedTarget?.gridX ?: currentRegion.gridX
        val gridY = selectedTarget?.gridY ?: currentRegion.gridY
        val handle = selectedTarget?.regionHandle ?: currentRegion.handle
        val isCurrent = gridX == currentRegion.gridX && gridY == currentRegion.gridY
        val block = mapBlocks[gridX to gridY]
        val isOnline = isCurrent || MapTiles.isBlockOnline(block)

        val currentRegionName = if (isCurrent) currentRegion.name?.takeIf { it.isNotBlank() } else null
        val regionName = selectedTarget?.regionName?.takeIf { it.isNotBlank() }
            ?: block?.name?.takeIf { it.isNotBlank() }
            ?: currentRegionName
            ?: "—"

        val access = block?.access ?: selectedTarget?.access ?: if (isCurrent) currentRegion.access else null
        val maturityLabel = MapTiles.ratingName(access)

        val itemsByType = mapItemsByRegion[handle].orEmpty()
        val agentDots = itemsByType[MapItemType.AGENT_LOCATIONS].orEmpty()
        val agentDotCount = agentDots.sumOf { it.extra.coerceAtLeast(1) }

        val residentCount: Int? = when {
            isCurrent -> maxOf(nearbyCount + 1, block?.agents ?: 0, agentDotCount)
            block != null -> maxOf(block.agents.coerceAtLeast(0), agentDotCount)
            agentDotCount > 0 -> agentDotCount
            else -> null
        }

        val waterHeightMeters: Int? = block?.waterHeight?.takeIf { it > 0 }
            ?: if (isCurrent) currentRegion.waterHeight?.toInt() else null
        val waterHeightLabel = waterHeightMeters?.let { "$it m" } ?: "—"

        val decodedFlags = block?.regionFlags?.let { MapTiles.decodeRegionFlags(it) }.orEmpty()

        val notableItems = ArrayList<MapItemInfo>()
        for (type in listOf(
            MapItemType.TELEHUB,
            MapItemType.INFOHUB,
            MapItemType.LAND_FOR_SALE,
            MapItemType.LAND_FOR_SALE_OLD,
            MapItemType.ADULT_LAND_FOR_SALE,
            MapItemType.PG_EVENT,
            MapItemType.MATURE_EVENT,
            MapItemType.ADULT_EVENT,
            MapItemType.POPULAR,
            MapItemType.CLASSIFIED,
        )) {
            if (overlayLayers.isItemTypeVisible(type)) {
                notableItems += itemsByType[type].orEmpty()
            }
        }

        val localX = selectedTarget?.localX ?: agentLocalX
        val localY = selectedTarget?.localY ?: agentLocalY
        val localZ = agentLocalZ

        return WorldMapSimInfoSnapshot(
            regionName = regionName,
            gridX = gridX,
            gridY = gridY,
            localX = localX,
            localY = localY,
            localZ = localZ,
            regionHandle = handle,
            isCurrentRegion = isCurrent,
            isOnline = isOnline,
            access = access,
            maturityLabel = maturityLabel,
            residentCount = residentCount,
            waterHeightLabel = waterHeightLabel,
            regionFlags = decodedFlags,
            agentDots = agentDots,
            mapItems = notableItems,
        )
    }

    fun formatSlurl(snapshot: WorldMapSimInfoSnapshot): String = MapTiles.formatSlurl(
        regionName = snapshot.regionName,
        localX = snapshot.localX.toInt(),
        localY = snapshot.localY.toInt(),
        localZ = snapshot.localZ.toInt(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorldMapSimInfoCard(
    snapshot: WorldMapSimInfoSnapshot,
    isBeaconActive: Boolean,
    onTeleport: () -> Unit,
    onToggleBeacon: () -> Unit,
    onCopySlurl: () -> Unit,
    onRefreshInfo: () -> Unit,
    onSelectMapItem: (MapItemInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val statusText = when {
        snapshot.isOnline -> stringResource(R.string.world_map_sim_status_online)
        snapshot.access == 254 -> stringResource(R.string.world_map_sim_status_offline)
        else -> stringResource(R.string.world_map_sim_status_water)
    }
    val statusTone = if (snapshot.isOnline) StatusBadgeTone.POSITIVE else StatusBadgeTone.ERROR

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("world_map_sim_info_card"),
        shape = MaterialTheme.shapes.small,
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = snapshot.regionName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("sim_info_region_name"),
                    )
                    Text(
                        text = stringResource(R.string.world_map_sim_grid_coords, snapshot.gridX, snapshot.gridY) +
                            " · (${snapshot.localX.toInt()}, ${snapshot.localY.toInt()}, ${snapshot.localZ.toInt()})",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                ThemedIconButton(
                    onClick = onRefreshInfo,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("sim_info_refresh_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.world_map_sim_refresh_info),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Status, maturity, resident count, and water height badges
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemedStatusBadge(
                    label = statusText,
                    tone = statusTone,
                    surface = cs.surfaceContainer,
                )
                SimInfoBadge(label = snapshot.maturityLabel, containerColor = cs.secondaryContainer, contentColor = cs.onSecondaryContainer)
                SimInfoBadge(
                    label = snapshot.residentCount?.let { MapScreenAccessibility.formatResidentCount(it).asString() } ?: "—",
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurfaceVariant,
                )
                SimInfoBadge(
                    label = stringResource(R.string.world_map_sim_water_height, snapshot.waterHeightLabel),
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurfaceVariant,
                )
            }

            // Decoded region flags
            if (snapshot.regionFlags.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.world_map_sim_flags_heading),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = cs.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (flag in snapshot.regionFlags) {
                        SimInfoBadge(
                            label = flag,
                            containerColor = cs.surfaceContainerHighest,
                            contentColor = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            // Map items (Telehubs, Infohubs, Events, Popular/Classifieds)
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
            Text(
                text = stringResource(R.string.world_map_sim_items_heading),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurfaceVariant,
            )
            if (snapshot.mapItems.isEmpty()) {
                Text(
                    text = stringResource(R.string.world_map_sim_items_empty),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    snapshot.mapItems.take(8).forEach { item ->
                        val typeLabel = MapItemType.label(item.itemType)
                        val title = item.name.takeIf { it.isNotBlank() } ?: typeLabel
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .audioClickable(role = Role.Button) { onSelectMapItem(item) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "$typeLabel · (${item.localX.toInt()}, ${item.localY.toInt()})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // Actions: Teleport, Set/Clear Beacon, Copy SLurl
            ThemedFlowActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
            ) {
                ThemedButton(
                    enabled = snapshot.isOnline,
                    onClick = onTeleport,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("sim_info_teleport_button"),
                ) {
                    Icon(Icons.Filled.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.world_map_landmarks_teleport))
                }
                ThemedButton(
                    onClick = onToggleBeacon,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("sim_info_beacon_button"),
                ) {
                    Icon(Icons.Filled.Place, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(
                            if (isBeaconActive) R.string.world_map_sim_clear_beacon else R.string.world_map_sim_set_beacon,
                        ),
                    )
                }
                ThemedButton(
                    onClick = onCopySlurl,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("sim_info_copy_slurl_button"),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.world_map_sim_copy_slurl))
                }
            }
        }
    }
}

@Composable
private fun SimInfoBadge(
    label: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
