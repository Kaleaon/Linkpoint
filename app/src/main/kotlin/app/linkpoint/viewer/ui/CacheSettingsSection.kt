package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.BucketStats
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheSummary
import app.linkpoint.viewer.CacheOperationState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.family
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointHaptics
import app.linkpoint.viewer.ui.components.LocalHapticsEnabled
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.ThemedStackedTrack
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.TrackSegment
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

private val CACHE_PRESETS_MB =
    listOf(
        512 to "512 MB",
        2048 to "2 GB",
        10240 to "10 GB",
        25600 to "25 GB",
        51200 to "50 GB",
        102400 to "100 GB",
    )

private val MIN_FREE_DISK_PRESETS_MB =
    listOf(
        256 to "256 MB",
        512 to "512 MB",
        1024 to "1 GB",
        2048 to "2 GB",
    )

private const val SLIDER_CURVE = 2.2

private fun mbToSliderPosition(mb: Int): Float {
    val min = AssetCacheManager.MIN_TOTAL_CACHE_MB.toDouble()
    val max = AssetCacheManager.MAX_TOTAL_CACHE_MB.toDouble()
    val norm = ((mb.toDouble() - min) / (max - min)).coerceIn(0.0, 1.0)
    return norm.pow(1.0 / SLIDER_CURVE).toFloat()
}

private fun sliderPositionToMb(pos: Float): Int {
    val min = AssetCacheManager.MIN_TOTAL_CACHE_MB.toDouble()
    val max = AssetCacheManager.MAX_TOTAL_CACHE_MB.toDouble()
    val curved = pos.toDouble().coerceIn(0.0, 1.0).pow(SLIDER_CURVE)
    val raw = min + curved * (max - min)
    // Snap cleanly to 64 MB steps below 4 GB and 512 MB steps above 4 GB (with 102400 exact top).
    val step = if (raw < 4096.0) 64.0 else 512.0
    return ((raw / step).roundToInt() * step.toInt())
        .coerceIn(AssetCacheManager.MIN_TOTAL_CACHE_MB, AssetCacheManager.MAX_TOTAL_CACHE_MB)
}

internal object CacheLimitInputCodec {
    /**
     * Parses a user-entered cache size in GB ([inGb] = true) or MB ([inGb] = false) and returns
     * the equivalent MiB value if within `[256 MB, 100 GB (102,400 MB)]`, or `null` if invalid
     * or out of range.
     */
    fun parseToMb(
        raw: String,
        inGb: Boolean,
        locale: Locale = Locale.getDefault(),
    ): Int? {
        val parsed = LocaleFormatters.parseDecimalDouble(raw, locale) ?: return null
        if (parsed <= 0.0) return null
        val mbDouble = if (inGb) parsed * 1024.0 else parsed
        val rounded = mbDouble.roundToInt()
        if (mbDouble < AssetCacheManager.MIN_TOTAL_CACHE_MB - 0.5 ||
            mbDouble > AssetCacheManager.MAX_TOTAL_CACHE_MB + 0.5
        ) {
            return null
        }
        return rounded.coerceIn(AssetCacheManager.MIN_TOTAL_CACHE_MB, AssetCacheManager.MAX_TOTAL_CACHE_MB)
    }

    fun formatForInput(
        mb: Int,
        inGb: Boolean,
        locale: Locale = Locale.getDefault(),
    ): String = if (!inGb) {
        mb.toString()
    } else {
        val gb = mb.toDouble() / 1024.0
        if (mb % 1024 == 0) {
            (mb / 1024).toString()
        } else {
            LocaleFormatters.formatTrimmedDecimal(gb, maxDecimals = 2, locale = locale)
        }
    }
}

private fun bucketAccentColor(
    bucket: CacheBucket,
    cs: ColorScheme,
): Color = when (bucket) {
    CacheBucket.SOUNDS -> cs.primary
    CacheBucket.STREAMING -> cs.secondary
    CacheBucket.TEXTURES -> cs.tertiary
    CacheBucket.MESHES_ASSETS -> cs.primary.copy(alpha = 0.55f)
    CacheBucket.GLTF_ASSETS -> cs.tertiary.copy(alpha = 0.72f)
    CacheBucket.DOWNLOADS -> cs.secondary.copy(alpha = 0.55f)
}

@Composable
private fun CacheStackedUsageChart(
    buckets: List<BucketStats>,
    totalLimitBytes: Long,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val segmentColors =
        remember(cs) {
            CacheBucket.entries.associateWith { bucketAccentColor(it, cs) }
        }
    val totalUsed = buckets.sumOf { it.bytesUsed.coerceAtLeast(0L) }
    val denom = maxOf(totalLimitBytes, totalUsed, 1L).toDouble()
    val segments = remember(buckets, denom, segmentColors, cs) {
        buckets.mapNotNull { stat ->
            if (stat.bytesUsed <= 0L) {
                null
            } else {
                TrackSegment(
                    fraction = (stat.bytesUsed.toDouble() / denom).toFloat(),
                    color = segmentColors[stat.bucket] ?: cs.primary,
                )
            }
        }
    }

    ThemedStackedTrack(
        segments = segments,
        modifier =
        modifier
            .semantics {
                contentDescription =
                    "Cache storage breakdown chart showing ${AssetCacheManager.formatBytes(
                        totalUsed,
                    )} used of ${AssetCacheManager.formatBytes(totalLimitBytes)}"
            }.testTag("settings_cache_stacked_chart"),
        height = 16.dp,
    )
}

@Composable
internal fun CacheOperationStatusBanner(
    state: CacheOperationState,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    when (state) {
        CacheOperationState.Idle -> Unit

        is CacheOperationState.Running -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus(state.label, mergeDescendants = true)
                    .testTag("settings_cache_operation_banner"),
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainerHigh,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CrystalLoader(
                        modifier = Modifier
                            .size(16.dp)
                            .testTag("settings_cache_operation_loader"),
                        variant = CrystalLoaderVariant.Inline,
                        contentDescription = null,
                    )
                    Text(
                        text = state.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        is CacheOperationState.Succeeded -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .linkpointPoliteStatus(state.message, mergeDescendants = true)
                    .testTag("settings_cache_operation_banner"),
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainerHigh,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.primary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        is CacheOperationState.Failed -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .linkpointAssertiveAlert(state.message, mergeDescendants = true)
                    .testTag("settings_cache_operation_banner"),
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainerHigh,
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = cs.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.storageAndCacheSettingsItems(host: ViewerHost) {
    item(key = "setting_storage_cache_panel") {
        val overview by host.cacheOverview.collectAsState()
        val cacheOperationState by host.cacheOperationState.collectAsState()
        val isCacheBusy = cacheOperationState is CacheOperationState.Running
        val activeGridLabel by host.activeGridDisplayLabel.collectAsState()
        val customGrids by host.customGrids.collectAsState()
        val limitMb by host.cacheTotalLimitMb.collectAsState()
        val autoPurgeEnabled by host.cacheAutoPurgeEnabled.collectAsState()
        val minFreeMb by host.cacheMinFreeDiskMb.collectAsState()
        val bgTelemetry by host.backgroundCacheTelemetry.collectAsState()
        val savedPwdCount by host.savedPasswordCount.collectAsState()
        val paletteKey by host.palette.collectAsState()
        val view = LocalView.current
        val hapticsEnabled = LocalHapticsEnabled.current
        var sliderMb by remember(limitMb) { mutableIntStateOf(limitMb) }
        var inputInGb by remember { mutableStateOf(true) }
        var limitInput by remember(limitMb, inputInGb) {
            mutableStateOf(CacheLimitInputCodec.formatForInput(limitMb, inputInGb))
        }
        var confirmClearCurrentGrid by remember { mutableStateOf(false) }
        var confirmClearAllGrids by remember { mutableStateOf(false) }
        var confirmClearPasswords by remember { mutableStateOf(false) }
        var pendingExternalLocation by remember { mutableStateOf<Boolean?>(null) }
        var pendingClearBucket by remember { mutableStateOf<CacheBucket?>(null) }
        var pendingClearGrid by remember { mutableStateOf<GridCacheSummary?>(null) }
        val cs = MaterialTheme.colorScheme
        val lp = LocalLinkpoint.current
        val storageAccent =
            SettingsThemeStyle.sectionAccent(
                SettingsSectionRole.STORAGE,
                Palettes.byKey(paletteKey).family(),
                cs,
                lp,
            )
        val keyboard = LocalSoftwareKeyboardController.current

        LaunchedEffect(Unit) {
            host.refreshCacheOverview()
        }

        val parsedInputMb =
            remember(limitInput, inputInGb) {
                CacheLimitInputCodec.parseToMb(limitInput, inputInGb)
            }
        val inputInvalid = limitInput.isNotBlank() && parsedInputMb == null
        val totalLimitBytes = sliderMb.toLong() * AssetCacheManager.BYTES_PER_MIB

        val applyTypedLimit: () -> Unit = {
            parsedInputMb?.let { targetMb ->
                sliderMb = targetMb
                host.setCacheTotalLimitMb(targetMb)
                limitInput = CacheLimitInputCodec.formatForInput(targetMb, inputInGb)
                keyboard?.hide()
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemedToolPanel(
                title = "Storage, Caches (Up to 100 GB) & Credentials",
                subtitle =
                buildString {
                    append(
                        "$activeGridLabel · ${AssetCacheManager.formatBytes(
                            overview.activeGridBytesUsed,
                        )} used of ${AssetCacheManager.formatMbBudget(sliderMb)}",
                    )
                    if (overview.cachedGridCount > 1 || overview.allGridsBytesUsed > overview.activeGridBytesUsed) {
                        append(
                            " (${AssetCacheManager.formatBytes(
                                overview.allGridsBytesUsed,
                            )} across ${overview.cachedGridCount} grids)",
                        )
                    }
                },
                accentColor = storageAccent,
                headerActions = {
                    ThemedIconButton(
                        onClick = { host.refreshCacheOverview() },
                        modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("settings_cache_refresh"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh cache stats")
                    }
                },
            ) {
                CacheOperationStatusBanner(state = cacheOperationState)
                CacheStackedUsageChart(
                    buckets = overview.buckets,
                    totalLimitBytes = totalLimitBytes,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (stat in overview.buckets) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier =
                                Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(bucketAccentColor(stat.bucket, cs)),
                            )
                            Text(
                                text = "${stat.bucket.label}: ${AssetCacheManager.formatBytes(stat.bytesUsed)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurface,
                            )
                        }
                    }
                }
                HorizontalDivider(color = cs.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        stringResource(
                            R.string.settings_cache_settings_max_total_limit,
                            AssetCacheManager.formatMbBudget(sliderMb),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        stringResource(
                            R.string.settings_cache_settings_free_space,
                            AssetCacheManager.formatBytes(overview.freeDiskBytes),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                if (overview.freeDiskBytes in 1 until totalLimitBytes) {
                    Text(
                        stringResource(R.string.settings_cache_settings_note_configured_cap_exceeds_current),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.tertiary,
                    )
                }
                ThemedLabeledSlider(
                    label = "Maximum total cache limit",
                    value = mbToSliderPosition(sliderMb).coerceIn(0f, 1f),
                    onValueChange = { pos ->
                        val nextMb = sliderPositionToMb(pos)
                        sliderMb = nextMb
                        limitInput = CacheLimitInputCodec.formatForInput(nextMb, inputInGb)
                    },
                    onValueChangeFinished = { host.setCacheTotalLimitMb(sliderMb) },
                    valueFormatter = { pos -> AssetCacheManager.formatMbBudget(sliderPositionToMb(pos)) },
                    showHeader = false,
                    sliderModifier = Modifier.testTag("settings_cache_budget_slider"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val limitErrorMessage =
                        if (inputInvalid) {
                            stringResource(
                                if (inputInGb) {
                                    R.string.settings_cache_limit_error_gb
                                } else {
                                    R.string.settings_cache_limit_error_mb
                                },
                            )
                        } else {
                            null
                        }
                    ThemedTextField(
                        value = limitInput,
                        onValueChange = { limitInput = it },
                        label = {
                            Text(
                                if (inputInGb) "Cache limit (GB, max 100)" else "Cache limit (MB, max 102400)",
                            )
                        },
                        singleLine = true,
                        isError = inputInvalid,
                        errorMessage = limitErrorMessage,
                        supportingText = {
                            Text(
                                limitErrorMessage ?: "Range: 256 MB (0.25 GB) – 100 GB (102,400 MB)",
                            )
                        },
                        keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { applyTypedLimit() }),
                        modifier = Modifier.weight(1f).testTag("settings_cache_limit_input"),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ThemedChip(
                                selected = inputInGb,
                                onClick = {
                                    inputInGb = true
                                    limitInput = CacheLimitInputCodec.formatForInput(sliderMb, true)
                                },
                                label = { Text("GB") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("settings_cache_unit_gb"),
                            )
                            ThemedChip(
                                selected = !inputInGb,
                                onClick = {
                                    inputInGb = false
                                    limitInput = CacheLimitInputCodec.formatForInput(sliderMb, false)
                                },
                                label = { Text("MB") },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("settings_cache_unit_mb"),
                            )
                        }
                        ThemedButton(
                            onClick = applyTypedLimit,
                            enabled = parsedInputMb != null && parsedInputMb != limitMb,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("settings_cache_limit_apply"),
                        ) {
                            Text(stringResource(R.string.settings_cache_settings_apply))
                        }
                    }
                }
                FlowRow(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((presetMb, label) in CACHE_PRESETS_MB) {
                        ThemedHudChip(
                            label = label,
                            selected = sliderMb == presetMb,
                            role = Role.RadioButton,
                            onClick = {
                                sliderMb = presetMb
                                limitInput = CacheLimitInputCodec.formatForInput(presetMb, inputInGb)
                                host.setCacheTotalLimitMb(presetMb)
                            },
                            modifier = Modifier.testTag("settings_cache_preset_$presetMb"),
                        )
                    }
                }
                HorizontalDivider(color = cs.outlineVariant)
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_cache_settings_store_caches_in_app_private),
                    summary =
                    if (!host.hasExternalCacheDir) {
                        "Unavailable on this device — using internal app cache"
                    } else if (overview.externalLocation) {
                        "App-private external cache (no storage permission required)"
                    } else {
                        "Internal app cache directory"
                    },
                    checked = overview.externalLocation,
                    enabled = host.hasExternalCacheDir && !isCacheBusy,
                    onCheckedChange = { pendingExternalLocation = it },
                    leadingContent = {
                        Icon(
                            imageVector =
                            if (overview.externalLocation) {
                                Icons.Filled.SdStorage
                            } else {
                                Icons.Filled.Storage
                            },
                            contentDescription = null,
                            tint = cs.secondary,
                        )
                    },
                    modifier = Modifier.testTag("settings_cache_external_switch"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = { confirmClearCurrentGrid = true },
                        enabled = !isCacheBusy,
                        modifier =
                        Modifier
                            .weight(
                                1f,
                            ).defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_cache_clear_current_grid"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_cache_settings_clear_current_grid))
                    }
                    ThemedButton(
                        onClick = { confirmClearAllGrids = true },
                        enabled = !isCacheBusy,
                        modifier =
                        Modifier
                            .weight(
                                1f,
                            ).defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_cache_clear_all"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_cache_settings_clear_all_grids))
                    }
                }
            }

            if (overview.gridEntries.isNotEmpty()) {
                val gridCount = overview.gridEntries.size
                val totalGridBytes = overview.gridEntries.sumOf { it.bytesUsed.coerceAtLeast(0L) }
                ThemedToolPanel(
                    title = stringResource(R.string.settings_cache_cached_grids_title),
                    subtitle = pluralStringResource(
                        R.plurals.settings_cache_cached_grids_subtitle,
                        gridCount,
                        AssetCacheManager.formatBytes(totalGridBytes),
                        gridCount,
                    ),
                    accentColor = storageAccent,
                    modifier = Modifier.testTag("settings_cache_cached_grids_panel"),
                ) {
                    overview.gridEntries.forEachIndexed { idx, entry ->
                        if (idx > 0) {
                            HorizontalDivider(color = cs.outlineVariant)
                        }
                        val gridLabel = remember(entry.gridKey, customGrids) {
                            host.resolveGridDisplayLabel(entry.gridKey)
                        }
                        val shareRatio = if (totalGridBytes > 0L) {
                            (entry.bytesUsed.toFloat() / totalGridBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val barColor = when {
                            entry.isActive -> cs.primary
                            idx % 2 == 1 -> cs.secondary
                            else -> cs.tertiary
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 64.dp)
                                .testTag("settings_cache_grid_row_${entry.gridKey}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = gridLabel,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (entry.isActive) {
                                        Text(
                                            text = stringResource(R.string.settings_cache_cached_grids_active_badge),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.primary,
                                            modifier = Modifier.testTag("settings_cache_grid_active_badge_${entry.gridKey}"),
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ThemedLinearTrack(
                                        progress = shareRatio,
                                        fillColor = barColor,
                                        height = 6.dp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = AssetCacheManager.formatBytes(entry.bytesUsed),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.testTag("settings_cache_grid_size_${entry.gridKey}"),
                                    )
                                }
                            }
                            ThemedButton(
                                onClick = { pendingClearGrid = entry },
                                enabled = !isCacheBusy,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_cache_clear_grid_${entry.gridKey}"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.settings_cache_settings_clear))
                            }
                        }
                    }
                }
            }

            if (overview.sharedExternalBytesUsed > 0L || overview.sharedExternalContributorBytes.isNotEmpty()) {
                val translationBytes =
                    overview.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS] ?: 0L
                val sharedWebViewBytes =
                    overview.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES] ?: 0L
                val sharedRows = listOf(
                    Triple(
                        AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                        stringResource(R.string.settings_cache_shared_translation_models_label),
                        translationBytes,
                    ),
                    Triple(
                        AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                        stringResource(R.string.settings_cache_shared_webview_overhead_label),
                        sharedWebViewBytes,
                    ),
                )
                ThemedToolPanel(
                    title = stringResource(R.string.settings_cache_shared_storage_title),
                    subtitle = stringResource(
                        R.string.settings_cache_shared_storage_subtitle,
                        AssetCacheManager.formatBytes(overview.sharedExternalBytesUsed),
                    ),
                    accentColor = storageAccent,
                    modifier = Modifier.testTag("settings_cache_shared_storage_panel"),
                ) {
                    sharedRows.forEachIndexed { idx, (contributorId, label, bytes) ->
                        if (idx > 0) {
                            HorizontalDivider(color = cs.outlineVariant)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_cache_shared_row_$contributorId"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = AssetCacheManager.formatBytes(bytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.testTag("settings_cache_shared_size_$contributorId"),
                            )
                        }
                    }
                }
            }

            ThemedToolPanel(
                title = "Background Caching & Auto-Purge",
                subtitle =
                if (autoPurgeEnabled) {
                    "Disk-threshold auto-purge active · ${bgTelemetry.avatarAssetsPrefetched} avatar assets warmed"
                } else {
                    "Auto-purge paused · async glTF & asset caching active"
                },
                accentColor = storageAccent,
            ) {
                ThemedSwitchRow(
                    title = stringResource(R.string.settings_cache_settings_automatic_disk_space_purging),
                    summary = stringResource(R.string.settings_cache_settings_automatically_evicts_older_cached_files),
                    checked = autoPurgeEnabled,
                    onCheckedChange = { next -> host.setCacheAutoPurgeEnabled(next) },
                    modifier = Modifier.testTag("settings_cache_autopurge_switch"),
                )
                HorizontalDivider(color = cs.outlineVariant)
                Text(
                    stringResource(
                        R.string.settings_cache_settings_minimum_free_disk_space_headroom,
                        AssetCacheManager.formatMbBudget(minFreeMb),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                )
                FlowRow(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((presetMb, label) in MIN_FREE_DISK_PRESETS_MB) {
                        ThemedHudChip(
                            label = label,
                            selected = minFreeMb == presetMb,
                            role = Role.RadioButton,
                            onClick = { host.setCacheMinFreeDiskMb(presetMb) },
                            modifier = Modifier.testTag("settings_cache_min_free_$presetMb"),
                        )
                    }
                }
                Text(
                    text =
                    if (overview.diskPressureActive) {
                        "Low disk headroom (${AssetCacheManager.formatBytes(
                            overview.freeDiskBytes,
                        )} free) — new cache writes are paused until headroom recovers."
                    } else {
                        "Disk headroom healthy (${AssetCacheManager.formatBytes(overview.freeDiskBytes)} free)."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overview.diskPressureActive) cs.error else cs.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_cache_disk_pressure_status"),
                )
                val bgSummary =
                    buildString {
                        append("Background writes: ${bgTelemetry.completedWrites}")
                        if (bgTelemetry.bytesWrittenInBackground > 0L) {
                            append(" (${AssetCacheManager.formatBytes(bgTelemetry.bytesWrittenInBackground)})")
                        }
                        if (bgTelemetry.gltfAssetsCached > 0L) {
                            append(" · ${bgTelemetry.gltfAssetsCached} glTF cached")
                        }
                        if (bgTelemetry.pendingWrites > 0) {
                            append(" · ${bgTelemetry.pendingWrites} queued")
                        }
                    }
                Text(
                    text = bgSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_cache_bg_telemetry"),
                )
                if (overview.totalAutoPurgedFiles > 0) {
                    Text(
                        text =
                        stringResource(
                            R.string.settings_cache_settings_auto_purged_older_asset_s,
                            overview.totalAutoPurgedFiles,
                            AssetCacheManager.formatBytes(overview.totalAutoPurgedBytes),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.tertiary,
                        modifier = Modifier.testTag("settings_cache_purge_history"),
                    )
                }
                ThemedButton(
                    onClick = {
                        LinkpointHaptics.perform(view, HapticEffect.CONFIRM, hapticsEnabled)
                        host.runBackgroundCacheMaintenanceNow()
                    },
                    enabled = !isCacheBusy,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_cache_purge_now"),
                    variant = ThemedButtonVariant.OUTLINED,
                ) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.settings_cache_settings_purge_older_assets_now))
                }
            }

            ThemedToolPanel(
                title = "Cache Buckets",
                subtitle = "Local sounds, streaming media, textures, meshes, glTF & downloads",
                accentColor = cs.secondary,
            ) {
                for ((idx, bucketStat) in overview.buckets.withIndex()) {
                    if (idx > 0) HorizontalDivider(color = cs.outlineVariant)
                    val bucket = bucketStat.bucket
                    val bucketColor = bucketAccentColor(bucket, cs)
                    val bucketRatio =
                        if (bucketStat.limitBytes > 0L) {
                            (bucketStat.bytesUsed.toFloat() / bucketStat.limitBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemedSwitchRow(
                                title = bucket.label,
                                summary = bucket.description,
                                checked = bucketStat.enabled,
                                onCheckedChange = { host.setCacheBucketEnabled(bucket, it) },
                                leadingContent = {
                                    Box(
                                        modifier =
                                        Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(bucketColor),
                                    )
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .testTag("settings_cache_toggle_${bucket.dirName}"),
                            )
                            ThemedButton(
                                onClick = { pendingClearBucket = bucket },
                                enabled = !isCacheBusy,
                                modifier =
                                Modifier
                                    .defaultMinSize(
                                        minHeight = 48.dp,
                                    ).testTag("settings_cache_clear_${bucket.dirName}"),
                                variant = ThemedButtonVariant.TEXT,
                            ) {
                                Text(stringResource(R.string.settings_cache_settings_clear))
                            }
                        }
                        ThemedLinearTrack(
                            progress = bucketRatio,
                            fillColor = bucketColor,
                            height = 6.dp,
                        )
                        val statsLine = buildString {
                            append(AssetCacheManager.formatBytes(bucketStat.bytesUsed))
                            append(" / ")
                            append(
                                if (bucketStat.enabled) {
                                    AssetCacheManager.formatBytes(bucketStat.limitBytes)
                                } else {
                                    "Disabled"
                                },
                            )
                            if (bucketStat.entryCount > 0) {
                                append(" · ${bucketStat.entryCount} items")
                            }
                            val totalLookups = bucketStat.hits + bucketStat.misses
                            if (totalLookups > 0L) {
                                append(" · ${bucketStat.hits} hits / ${bucketStat.misses} misses")
                            }
                        }
                        Text(
                            statsLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_cache_settings_saved_login_passwords_aes_gcm),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (savedPwdCount == 0) {
                            "No passwords saved on this device. You can opt in per account on the login screen."
                        } else {
                            "$savedPwdCount encrypted account password(s) stored in Android Keystore."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                    ThemedButton(
                        enabled = savedPwdCount > 0,
                        onClick = { confirmClearPasswords = true },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(
                                minHeight = 48.dp,
                            ).testTag("settings_clear_saved_passwords"),
                        variant = ThemedButtonVariant.OUTLINED,
                    ) {
                        Icon(Icons.Filled.LockReset, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_cache_settings_clear_all_saved_passwords, savedPwdCount))
                    }
                }
            }
        }

        if (confirmClearCurrentGrid) {
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_settings_clear_current_grid_title, activeGridLabel),
                message =
                stringResource(
                    R.string.settings_cache_settings_clear_current_grid_body,
                    activeGridLabel,
                    AssetCacheManager.formatBytes(overview.activeGridBytesUsed),
                ),
                confirmLabel = stringResource(R.string.settings_cache_settings_clear_grid_confirm),
                onConfirm = {
                    confirmClearCurrentGrid = false
                    host.clearAllCaches()
                },
                onDismiss = { confirmClearCurrentGrid = false },
                confirmTestTag = "settings_cache_clear_current_grid_confirm",
            )
        }

        if (confirmClearAllGrids) {
            val totalReclaimableBytes = overview.allGridsBytesUsed + overview.sharedExternalBytesUsed
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_settings_clear_all_grids_title),
                message =
                stringResource(
                    R.string.settings_cache_settings_clear_all_grids_body,
                    AssetCacheManager.formatBytes(totalReclaimableBytes),
                ),
                confirmLabel = stringResource(R.string.settings_cache_settings_clear_all),
                onConfirm = {
                    confirmClearAllGrids = false
                    host.clearAllGridCaches()
                },
                onDismiss = { confirmClearAllGrids = false },
                confirmTestTag = "settings_cache_clear_all_grids_confirm",
            )
        }

        pendingExternalLocation?.let { targetExternal ->
            val targetLabel = if (targetExternal) "app-private external storage" else "internal app cache"
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_confirm_switch_root_title),
                message = stringResource(R.string.settings_cache_confirm_switch_root_message, targetLabel),
                confirmLabel = stringResource(R.string.settings_cache_confirm_switch_root_action),
                onConfirm = {
                    pendingExternalLocation = null
                    host.setCacheLocationExternal(targetExternal)
                },
                onDismiss = { pendingExternalLocation = null },
                confirmTestTag = "settings_cache_switch_root_confirm",
            )
        }

        pendingClearBucket?.let { bucket ->
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_confirm_clear_bucket_title, bucket.label),
                message = stringResource(R.string.settings_cache_confirm_clear_bucket_message, bucket.label),
                confirmLabel = stringResource(R.string.settings_cache_settings_clear),
                onConfirm = {
                    pendingClearBucket = null
                    host.clearCacheBucket(bucket)
                },
                onDismiss = { pendingClearBucket = null },
                confirmTestTag = "settings_cache_clear_bucket_confirm",
            )
        }

        pendingClearGrid?.let { target ->
            val targetLabel = remember(target.gridKey, customGrids) {
                host.resolveGridDisplayLabel(target.gridKey)
            }
            val formattedSize = AssetCacheManager.formatBytes(target.bytesUsed)
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_settings_clear_current_grid_title, targetLabel),
                message = if (target.isActive) {
                    stringResource(
                        R.string.settings_cache_settings_clear_current_grid_body,
                        targetLabel,
                        formattedSize,
                    )
                } else {
                    stringResource(
                        R.string.settings_cache_cached_grids_clear_inactive_body,
                        targetLabel,
                        formattedSize,
                    )
                },
                confirmLabel = stringResource(R.string.settings_cache_settings_clear_grid_confirm),
                onConfirm = {
                    pendingClearGrid = null
                    host.clearGridCache(target.gridKey)
                },
                onDismiss = { pendingClearGrid = null },
                confirmTestTag = "settings_cache_clear_grid_confirm",
                dismissTestTag = "settings_cache_clear_grid_dismiss",
            )
        }

        if (confirmClearPasswords) {
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_settings_clear_saved_passwords),
                message = stringResource(R.string.settings_cache_settings_removes_all_saved_encrypted_passwords),
                confirmLabel = stringResource(R.string.settings_cache_settings_remove_passwords),
                onConfirm = {
                    confirmClearPasswords = false
                    host.clearAllSavedPasswords()
                },
                onDismiss = { confirmClearPasswords = false },
                confirmTestTag = "settings_clear_saved_passwords_confirm",
            )
        }
    }
}
