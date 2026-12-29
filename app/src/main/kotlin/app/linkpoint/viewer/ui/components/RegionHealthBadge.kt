package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook

/**
 * Compact status indicator showing whether a region is Online or Offline based on fresh
 * [MapBlockInfo] data. Renders nothing when [health] is [MapTiles.RegionHealth.UNKNOWN].
 */
@Composable
fun RegionHealthBadge(
    health: MapTiles.RegionHealth,
    modifier: Modifier = Modifier,
    testTag: String = "teleport_region_health_badge",
) {
    if (!MapTiles.showsDestinationBadge(health)) return
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val healthLabel = stringResource(
        if (health == MapTiles.RegionHealth.ONLINE) {
            R.string.world_map_sim_status_online
        } else {
            R.string.world_map_sim_status_offline
        },
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
        modifier = modifier
            .clearAndSetSemantics {
                contentDescription = healthLabel
                this.testTag = testTag
            },
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    if (health == MapTiles.RegionHealth.ONLINE) {
                        cs.primary
                    } else {
                        cs.error
                    },
                ),
        )
        Text(
            text = healthLabel,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * Convenience overload that evaluates [MapTiles.regionHealth] from held [MapBlockInfo] data
 * and omits the badge whenever the verdict is [MapTiles.RegionHealth.UNKNOWN].
 */
@Composable
fun RegionHealthBadge(
    block: MapBlockInfo?,
    fetchedAtMs: Long,
    modifier: Modifier = Modifier,
    nowMs: Long = System.currentTimeMillis(),
    testTag: String = "teleport_region_health_badge",
) {
    val health = MapTiles.regionHealth(block, fetchedAtMs, nowMs)
    RegionHealthBadge(
        health = health,
        modifier = modifier,
        testTag = testTag,
    )
}
