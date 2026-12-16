package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedHudSurface
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.world.WorldStats

/**
 * Expanded live Performance Monitor Overlay displayed on [WorldScreen] when activated from
 * Developer Settings (`host.performanceMonitorEnabled`). All counters come directly from
 * [WorldStats] and [PredictivePreloadTelemetry]; unmeasured values display `"—"`.
 */
@Composable
internal fun WorldPerformanceMonitorOverlay(
    stats: WorldStats,
    vramBudgetMb: Int,
    preloadTelemetry: PredictivePreloadTelemetry,
    diagnosticHudEnabled: Boolean,
    onDisableOverlay: () -> Unit,
    modifier: Modifier = Modifier,
    maxWidth: Dp = HUD_PERF_OVERLAY_MAX_WIDTH,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current

    val fpsColor = when {
        stats.fps <= 0 -> cs.onSurfaceVariant
        stats.fps >= (stats.targetFps * 0.8f).toInt().coerceAtLeast(24) -> lp.ok
        stats.fps >= 20 -> lp.warn
        else -> cs.error
    }
    val frameTimeText = if (stats.frameTimeMs > 0f && stats.fps > 0) {
        LocaleFormatters.formatMilliseconds(stats.frameTimeMs)
    } else {
        "—"
    }
    val fpsText = if (stats.fps > 0) "${stats.fps}" else "—"
    val syncLabel = when {
        stats.batterySaverActive -> "Eco ${stats.maxRenderScalePercent}%"
        stats.vsyncStatus.isNotBlank() -> "${stats.vsyncStatus} (${stats.maxRenderScalePercent}%)"
        else -> "${stats.maxRenderScalePercent}%"
    }
    val effectiveMaxWidth = maxWidth.coerceIn(HUD_PERF_OVERLAY_MIN_WIDTH, HUD_PERF_OVERLAY_MAX_WIDTH)

    ThemedHudSurface(
        modifier = modifier
            .widthIn(min = HUD_PERF_OVERLAY_MIN_WIDTH, max = effectiveMaxWidth)
            .testTag("world_performance_monitor_overlay"),
        accentColor = fpsColor,
        showTopStrip = true,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Speed,
                    contentDescription = null,
                    tint = fpsColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.world_world_performance_perf_fps, stats.engineLabel, fpsText, stats.targetFps, frameTimeText),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = fpsColor,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                ThemedIconButton(
                    onClick = onDisableOverlay,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("world_perf_overlay_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Hide Performance Monitor Overlay",
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))

            Text(
                text = stringResource(R.string.world_world_performance_scene_drawn_culled_lights_water, stats.drawn, stats.objectsInRegion, stats.culled, stats.lights, stats.waterPrims),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurface,
            )
            Text(
                text = stringResource(R.string.world_world_performance_avatars_att_gpu_skin_jelly, stats.avatars, stats.attachments, stats.gpuSkinned, stats.jellyDolls),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurface,
            )
            Text(
                text = stringResource(R.string.world_world_performance_vram_mb_sync_csm_ibl, stats.vramUsedMb, vramBudgetMb, syncLabel, if (stats.sunShadowsActive) "On" else "Off", if (stats.dynamicSkyIbl) "On" else "Off"),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.world_world_performance_queue_m_t_fail_ptcl, stats.meshesPending, stats.texturesPending, stats.meshesFailed, stats.particles, preloadTelemetry.totalMipsDecoded, preloadTelemetry.totalMipsUpgraded, if (diagnosticHudEnabled) "On" else "Off"),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
            )
        }
    }
}
