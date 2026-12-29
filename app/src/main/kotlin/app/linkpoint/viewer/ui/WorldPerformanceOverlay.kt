package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.diagnostics.AssetFetcherTelemetry
import app.linkpoint.core.diagnostics.AssetPipelineTelemetry
import app.linkpoint.core.diagnostics.NetworkTelemetry
import app.linkpoint.core.diagnostics.TextureStreamerTelemetry
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedHudSurface
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.audioClickable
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
    assetTelemetry: AssetPipelineTelemetry? = null,
    streamerStats: TextureStreamerTelemetry? = null,
    networkTelemetry: NetworkTelemetry? = null,
    simTelemetry: SimTelemetry? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    var assetSectionExpanded by rememberSaveable { mutableStateOf(false) }
    var networkSectionExpanded by rememberSaveable { mutableStateOf(false) }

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
    val hasPacingSamples = stats.frameSampleCount > 0
    val p50Text = if (hasPacingSamples && stats.p50FrameMs > 0f) {
        LocaleFormatters.formatMilliseconds(stats.p50FrameMs)
    } else {
        "—"
    }
    val p95Text = if (hasPacingSamples && stats.p95FrameMs > 0f) {
        LocaleFormatters.formatMilliseconds(stats.p95FrameMs)
    } else {
        "—"
    }
    val p99Text = if (hasPacingSamples && stats.p99FrameMs > 0f) {
        LocaleFormatters.formatMilliseconds(stats.p99FrameMs)
    } else {
        "—"
    }
    val jankText = if (hasPacingSamples) {
        val jankPctText = LocaleFormatters.formatDecimal(stats.jankPercent, decimals = 1)
        "${stats.jankFrames}/${stats.frameSampleCount} ($jankPctText%)"
    } else {
        "—"
    }
    val cpuFrameText = if (stats.cpuFrameMs > 0f) {
        LocaleFormatters.formatMilliseconds(stats.cpuFrameMs)
    } else {
        "—"
    }
    val gpuFrameText = if (stats.gpuFrameMs > 0f) {
        LocaleFormatters.formatMilliseconds(stats.gpuFrameMs)
    } else {
        "—"
    }
    val uiToSwapText = if (stats.uiToSwapMs > 0f) {
        LocaleFormatters.formatMilliseconds(stats.uiToSwapMs)
    } else {
        "—"
    }
    val sourceBadge = if (stats.frameMetricsActive) {
        stringResource(R.string.world_world_performance_source_frame_metrics)
    } else {
        stringResource(R.string.world_world_performance_source_fallback)
    }
    val hasPhaseSamples = hasPacingSamples ||
        stats.syncPhaseMs > 0f ||
        stats.avatarSkinPhaseMs > 0f ||
        stats.uiPhaseMs > 0f ||
        stats.swapPhaseMs > 0f
    val syncPhaseText = if (hasPhaseSamples) LocaleFormatters.formatMilliseconds(stats.syncPhaseMs) else "—"
    val skinPhaseText = if (hasPhaseSamples) LocaleFormatters.formatMilliseconds(stats.avatarSkinPhaseMs) else "—"
    val uiPhaseText = if (hasPhaseSamples) LocaleFormatters.formatMilliseconds(stats.uiPhaseMs) else "—"
    val swapPhaseText = if (hasPhaseSamples) LocaleFormatters.formatMilliseconds(stats.swapPhaseMs) else "—"
    val hasDrawLoad = hasPacingSamples || stats.drawCalls > 0 || stats.triangleCount > 0
    val drawCallsText = if (hasDrawLoad) LocaleFormatters.formatInteger(stats.drawCalls) else "—"
    val kTrisText = if (hasDrawLoad) LocaleFormatters.formatDecimal(stats.triangleCount / 1000f, decimals = 1) else "—"
    val trackedGpuMb = if (stats.trackedGpuMemoryMb > 0) stats.trackedGpuMemoryMb else stats.vramUsedMb
    val nativePssText = if (stats.nativePssMb >= 0) "${stats.nativePssMb}" else "—"
    val gfxPssText = if (stats.graphicsPssMb >= 0) "${stats.graphicsPssMb}" else "—"
    val totalPssText = if (stats.totalPssMb >= 0) "${stats.totalPssMb}" else "—"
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
                        contentDescription = stringResource(R.string.world_perf_overlay_hide_cd),
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))

            Text(
                text = stringResource(
                    R.string.world_world_performance_pacing_percentiles_jank,
                    p50Text,
                    p95Text,
                    p99Text,
                    jankText,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurface,
                modifier = Modifier.testTag("world_perf_overlay_pacing_row"),
            )
            Text(
                text = stringResource(
                    R.string.world_world_performance_cpu_gpu_ui_source,
                    cpuFrameText,
                    gpuFrameText,
                    uiToSwapText,
                    sourceBadge,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurface,
                modifier = Modifier.testTag("world_perf_overlay_cpu_gpu_row"),
            )
            Text(
                text = stringResource(
                    R.string.world_world_performance_phases_sync_skin_ui_swap,
                    syncPhaseText,
                    skinPhaseText,
                    uiPhaseText,
                    swapPhaseText,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("world_perf_overlay_phases_row"),
            )
            Text(
                text = stringResource(
                    R.string.world_world_performance_draw_calls_ktris,
                    drawCallsText,
                    kTrisText,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurface,
                modifier = Modifier.testTag("world_perf_overlay_draw_load_row"),
            )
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
            val onLabel = stringResource(R.string.world_always_run_state_on)
            val offLabel = stringResource(R.string.settings_cellular_data_saver_mode_off)
            Text(
                text = stringResource(
                    R.string.world_world_performance_memory_gpu_pss,
                    trackedGpuMb,
                    vramBudgetMb,
                    stats.textureMemoryMb,
                    stats.geometryMemoryMb,
                    stats.shadowBufferMemoryMb,
                    nativePssText,
                    gfxPssText,
                    totalPssText,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("world_perf_overlay_memory_row"),
            )
            Text(
                text = stringResource(
                    R.string.world_world_performance_vram_mb_sync_csm_ibl,
                    trackedGpuMb,
                    vramBudgetMb,
                    syncLabel,
                    if (stats.sunShadowsActive) onLabel else offLabel,
                    if (stats.dynamicSkyIbl) onLabel else offLabel,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.world_world_performance_queue_m_t_fail_ptcl,
                    stats.meshesPending,
                    stats.texturesPending,
                    stats.meshesFailed,
                    stats.particles,
                    preloadTelemetry.totalMipsDecoded,
                    preloadTelemetry.totalMipsUpgraded,
                    if (diagnosticHudEnabled) onLabel else offLabel,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
            )

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))

            PerfOverlaySectionToggle(
                title = stringResource(R.string.world_perf_overlay_section_asset_pipeline),
                expanded = assetSectionExpanded,
                onToggle = { assetSectionExpanded = !assetSectionExpanded },
                testTag = "world_perf_overlay_asset_toggle",
            )
            if (assetSectionExpanded) {
                PerfOverlayAssetSection(
                    assetTelemetry = assetTelemetry,
                    streamerStats = streamerStats,
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))

            PerfOverlaySectionToggle(
                title = stringResource(R.string.world_perf_overlay_section_network_sim),
                expanded = networkSectionExpanded,
                onToggle = { networkSectionExpanded = !networkSectionExpanded },
                testTag = "world_perf_overlay_network_toggle",
            )
            if (networkSectionExpanded) {
                PerfOverlayNetworkSection(
                    networkTelemetry = networkTelemetry,
                    simTelemetry = simTelemetry,
                )
            }
        }
    }
}

@Composable
private fun PerfOverlaySectionToggle(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    testTag: String,
) {
    val cs = MaterialTheme.colorScheme
    val stateText = stringResource(
        if (expanded) {
            R.string.world_perf_overlay_section_expanded
        } else {
            R.string.world_perf_overlay_section_collapsed
        },
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .audioClickable(role = Role.Button, onClick = onToggle)
            .semantics(mergeDescendants = true) {
                stateDescription = stateText
            }
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
            ),
            color = cs.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = null,
            tint = cs.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun PerfOverlayAssetSection(
    assetTelemetry: AssetPipelineTelemetry?,
    streamerStats: TextureStreamerTelemetry?,
) {
    val cs = MaterialTheme.colorScheme
    val texDecodeText = formatDecodeSummary(assetTelemetry?.textures)
    val meshDecodeText = formatDecodeSummary(assetTelemetry?.meshes)
    val matDecodeText = formatDecodeSummary(assetTelemetry?.materials)
    val hasCacheStats = assetTelemetry != null && assetTelemetry.hasAnyActivity
    val ramHitText = assetTelemetry?.ramHitRate?.let { "${LocaleFormatters.formatDecimal(it * 100f, decimals = 0)}%" } ?: "—"
    val diskHitText = assetTelemetry?.diskHitRate?.let { "${LocaleFormatters.formatDecimal(it * 100f, decimals = 0)}%" } ?: "—"
    val missText = if (hasCacheStats) LocaleFormatters.formatInteger(assetTelemetry.totalMisses.toInt()) else "—"
    val errText = if (hasCacheStats) LocaleFormatters.formatInteger(assetTelemetry.totalHttpErrors.toInt()) else "—"
    val activeHttpText = if (hasCacheStats) LocaleFormatters.formatInteger(assetTelemetry.totalActiveHttp) else "—"
    val qText = streamerStats?.let { LocaleFormatters.formatInteger(it.queuedCount) } ?: "—"
    val actText = streamerStats?.let { LocaleFormatters.formatInteger(it.activeCount) } ?: "—"
    val gpuCountText = streamerStats?.let { LocaleFormatters.formatInteger(it.readyForGpuCount) } ?: "—"
    val gpuMbText = streamerStats?.let { LocaleFormatters.formatDecimal(it.readyForGpuBytes / (1024f * 1024f), decimals = 1) } ?: "—"
    val failText = streamerStats?.let { LocaleFormatters.formatInteger(it.failedStreams.toInt()) } ?: "—"

    Column(
        modifier = Modifier.testTag("world_perf_overlay_asset_section"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(
                R.string.world_perf_overlay_asset_decode,
                texDecodeText,
                meshDecodeText,
                matDecodeText,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurface,
            modifier = Modifier.testTag("world_perf_overlay_asset_decode_row"),
        )
        Text(
            text = stringResource(
                R.string.world_perf_overlay_asset_cache,
                ramHitText,
                diskHitText,
                missText,
                errText,
                activeHttpText,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("world_perf_overlay_asset_cache_row"),
        )
        Text(
            text = stringResource(
                R.string.world_perf_overlay_asset_streamer,
                qText,
                actText,
                gpuCountText,
                gpuMbText,
                failText,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("world_perf_overlay_asset_streamer_row"),
        )
    }
}

@Composable
private fun PerfOverlayNetworkSection(
    networkTelemetry: NetworkTelemetry?,
    simTelemetry: SimTelemetry?,
) {
    val cs = MaterialTheme.colorScheme
    val hasUdp = networkTelemetry != null && networkTelemetry.hasUdpActivity
    val inKbpsText = if (hasUdp) LocaleFormatters.formatDecimal(networkTelemetry.udpInKbps, decimals = 1) else "—"
    val outKbpsText = if (hasUdp) LocaleFormatters.formatDecimal(networkTelemetry.udpOutKbps, decimals = 1) else "—"
    val lossText = if (hasUdp) "${LocaleFormatters.formatDecimal(networkTelemetry.windowPacketLossRatio * 100f, decimals = 1)}%" else "—"
    val resentText = if (hasUdp) LocaleFormatters.formatInteger(networkTelemetry.packetsResent.toInt()) else "—"
    val lostText = if (hasUdp) LocaleFormatters.formatInteger(networkTelemetry.packetsLost.toInt()) else "—"
    val pingMs = networkTelemetry?.pingRttMs ?: simTelemetry?.pingRttMs
    val pingText = pingMs?.let { LocaleFormatters.formatMilliseconds(it.toFloat()) } ?: "—"
    val hasEq = networkTelemetry != null && networkTelemetry.hasEventQueueSamples
    val eqLastText = if (hasEq) {
        networkTelemetry.eventQueueLastPollMs?.let { LocaleFormatters.formatMilliseconds(it.toFloat()) } ?: "—"
    } else {
        "—"
    }
    val eqAvgText = if (hasEq) {
        networkTelemetry.eventQueueAvgPollMs?.let { LocaleFormatters.formatMilliseconds(it) } ?: "—"
    } else {
        "—"
    }
    val eqMaxText = if (hasEq) {
        networkTelemetry.eventQueueMaxPollMs?.let { LocaleFormatters.formatMilliseconds(it.toFloat()) } ?: "—"
    } else {
        "—"
    }
    val hasSim = simTelemetry != null && simTelemetry.hasLiveSample
    val simFpsText = if (hasSim) {
        simTelemetry.simFps?.let { LocaleFormatters.formatDecimal(it, decimals = 1) } ?: "—"
    } else {
        "—"
    }
    val tdText = if (hasSim) {
        simTelemetry.timeDilation?.let { LocaleFormatters.formatDecimal(it, decimals = 2) } ?: "—"
    } else {
        "—"
    }
    val physText = if (hasSim) {
        simTelemetry.physicsFps?.let { LocaleFormatters.formatDecimal(it, decimals = 1) } ?: "—"
    } else {
        "—"
    }
    val agentsText = if (hasSim) {
        simTelemetry.activeAgents?.let { LocaleFormatters.formatInteger(it) } ?: "—"
    } else {
        "—"
    }
    val scriptsText = if (hasSim) {
        simTelemetry.activeScripts?.let { LocaleFormatters.formatInteger(it) } ?: "—"
    } else {
        "—"
    }

    Column(
        modifier = Modifier.testTag("world_perf_overlay_network_section"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(
                R.string.world_perf_overlay_network_udp,
                inKbpsText,
                outKbpsText,
                lossText,
                resentText,
                lostText,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurface,
            modifier = Modifier.testTag("world_perf_overlay_network_udp_row"),
        )
        Text(
            text = stringResource(
                R.string.world_perf_overlay_network_eq,
                pingText,
                eqLastText,
                eqAvgText,
                eqMaxText,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("world_perf_overlay_network_eq_row"),
        )
        Text(
            text = stringResource(
                R.string.world_perf_overlay_network_sim,
                simFpsText,
                tdText,
                physText,
                agentsText,
                scriptsText,
            ),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("world_perf_overlay_network_sim_row"),
        )
    }
}

private fun formatDecodeSummary(fetcher: AssetFetcherTelemetry?): String {
    if (fetcher == null || fetcher.decodeCount <= 0L) return "—"
    return LocaleFormatters.formatMilliseconds(fetcher.decodeAvgMs)
}
