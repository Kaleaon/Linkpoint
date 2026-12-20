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
import app.linkpoint.core.cache.CacheOverview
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

private val CACHE_PRESETS_MB = listOf(512, 2048, 10240, 25600, 51200, 102400)

private val MIN_FREE_DISK_PRESETS_MB = listOf(256, 512, 1024, 2048)

@Composable
private fun cachePresetLabel(presetMb: Int): String = if (presetMb >= 1024 && presetMb % 1024 == 0) {
    stringResource(R.string.settings_cache_size_gb, presetMb / 1024)
} else {
    stringResource(R.string.settings_cache_size_mb, presetMb)
}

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

    val breakdownChartCd = stringResource(
        R.string.settings_cache_breakdown_chart_cd,
        AssetCacheManager.formatBytes(totalUsed),
        AssetCacheManager.formatBytes(totalLimitBytes),
    )
    ThemedStackedTrack(
        segments = segments,
        modifier =
        modifier
            .semantics {
                contentDescription = breakdownChartCd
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

internal enum class CacheSectionMode {
    ALL,
    PREFS,
    CACHE,
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.storageAndCacheSettingsItems(
    host: ViewerHost,
    mode: CacheSectionMode = CacheSectionMode.ALL,
) {
    val showPrefs = mode != CacheSectionMode.CACHE
    val showCache = mode != CacheSectionMode.PREFS
    item(key = "setting_storage_cache_panel") {
        val overview by host.cacheOverview.collectAsState()
        val cacheOperationState by host.cacheOperationState.collectAsState()
        val isCacheBusy = cacheOperationState is CacheOperationState.Running
        val activeGridLabel by host.activeGridDisplayLabel.collectAsState()
        val customGrids by host.customGrids.collectAsState()
        val limitMb by host.cacheTotalLimitMb.collectAsState()
        val savedPwdCount by host.savedPasswordCount.collectAsState()
        val paletteKey by host.palette.collectAsState()
        var sliderMb by remember(limitMb) { mutableIntStateOf(limitMb) }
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

        LaunchedEffect(Unit) {
            host.refreshCacheOverview()
        }

        val totalLimitBytes = sliderMb.toLong() * AssetCacheManager.BYTES_PER_MIB

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ThemedToolPanel(
                title = stringResource(R.string.settings_cache_storage_panel_title),
                subtitle =
                if (overview.cachedGridCount > 1 || overview.allGridsBytesUsed > overview.activeGridBytesUsed) {
                    pluralStringResource(
                        R.plurals.settings_cache_storage_panel_subtitle_multigrid,
                        overview.cachedGridCount,
                        activeGridLabel,
                        AssetCacheManager.formatBytes(overview.activeGridBytesUsed),
                        AssetCacheManager.formatMbBudget(sliderMb),
                        AssetCacheManager.formatBytes(overview.allGridsBytesUsed),
                        overview.cachedGridCount,
                    )
                } else {
                    stringResource(
                        R.string.settings_cache_storage_panel_subtitle,
                        activeGridLabel,
                        AssetCacheManager.formatBytes(overview.activeGridBytesUsed),
                        AssetCacheManager.formatMbBudget(sliderMb),
                    )
                },
                accentColor = storageAccent,
                headerActions = {
                    ThemedIconButton(
                        onClick = { host.refreshCacheOverview() },
                        enabled = !isCacheBusy,
                        modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("settings_cache_refresh"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.settings_cache_refresh_stats_cd))
                    }
                },
            ) {
                CacheOperationStatusBanner(state = cacheOperationState)
                if (showCache) {
                    CacheUsageOverviewSection(
                        overview = overview,
                        totalLimitBytes = totalLimitBytes,
                    )
                }
                if (showCache && showPrefs) {
                    HorizontalDivider(color = cs.outlineVariant)
                }
                if (showPrefs) {
                    CacheBudgetAndLocationControls(
                        host = host,
                        overview = overview,
                        isCacheBusy = isCacheBusy,
                        limitMb = limitMb,
                        sliderMb = sliderMb,
                        onSliderMbChange = { sliderMb = it },
                        onRequestExternalLocation = { pendingExternalLocation = it },
                    )
                }
                if (showCache) {
                    CachePurgeActionRow(
                        isCacheBusy = isCacheBusy,
                        onClearCurrentGrid = { confirmClearCurrentGrid = true },
                        onClearAllGrids = { confirmClearAllGrids = true },
                    )
                }
            }

            if (showCache && overview.gridEntries.isNotEmpty()) {
                CacheCachedGridsPanel(
                    host = host,
                    overview = overview,
                    storageAccent = storageAccent,
                    isCacheBusy = isCacheBusy,
                    onRequestClearGrid = { pendingClearGrid = it },
                )
            }

            if (showCache && (overview.sharedExternalBytesUsed > 0L || overview.sharedExternalContributorBytes.isNotEmpty())) {
                CacheSharedAppStoragePanel(
                    overview = overview,
                    storageAccent = storageAccent,
                )
            }

            if (showPrefs) {
                CacheBackgroundMaintenancePanel(
                    host = host,
                    overview = overview,
                    storageAccent = storageAccent,
                    isCacheBusy = isCacheBusy,
                )
            }

            if (showCache) {
                CachePerBucketStoragePanel(
                    host = host,
                    overview = overview,
                    isCacheBusy = isCacheBusy,
                    onRequestClearBucket = { pendingClearBucket = it },
                )
                CacheSavedPasswordsCard(
                    savedPwdCount = savedPwdCount,
                    onRequestClearPasswords = { confirmClearPasswords = true },
                )
            }
        }

        if (confirmClearCurrentGrid) {
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_settings_clear_current_grid_title, activeGridLabel),
                message =
                stringResource(
                    R.string.settings_cache_settings_clear_current_grid_body,
                    activeGridLabel,
                    AssetCacheManager.formatBytes(overview.activeGridReclaimableBytes),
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
            val totalReclaimableBytes = overview.clearAllReclaimableBytes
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
            val bucketLabel = stringResource(bucket.labelRes())
            ConfirmDestructiveDialog(
                title = stringResource(R.string.settings_cache_confirm_clear_bucket_title, bucketLabel),
                message = stringResource(R.string.settings_cache_confirm_clear_bucket_message, bucketLabel),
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
            val formattedSize = AssetCacheManager.formatBytes(target.reclaimableBytes)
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

@Composable
private fun sharedContributorLabel(contributorId: String): String = when (contributorId) {
    AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS ->
        stringResource(R.string.settings_cache_shared_translation_models_label)

    AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES ->
        stringResource(R.string.settings_cache_shared_webview_overhead_label)

    AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE ->
        stringResource(R.string.settings_cache_shared_filamat_cache_label)

    AssetCacheManager.CONTRIBUTOR_OUTFIT_LOOKBOOK ->
        stringResource(R.string.settings_cache_shared_outfit_lookbook_label)

    AssetCacheManager.CONTRIBUTOR_BUG_REPORTS ->
        stringResource(R.string.settings_cache_shared_bug_reports_label)

    AssetCacheManager.CONTRIBUTOR_CHAT_LOGS ->
        stringResource(R.string.settings_cache_shared_chat_logs_label)

    AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX ->
        stringResource(R.string.settings_cache_shared_appsearch_index_label)

    AssetCacheManager.CONTRIBUTOR_NOTECARD_DRAFTS ->
        stringResource(R.string.settings_cache_shared_notecard_drafts_label)

    else ->
        contributorId
            .split('_', '-')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                }
            }
            .ifBlank { stringResource(R.string.settings_cache_shared_unknown_contributor_label) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CacheUsageOverviewSection(
    overview: CacheOverview,
    totalLimitBytes: Long,
) {
    val cs = MaterialTheme.colorScheme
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
                    text = "${stringResource(stat.bucket.labelRes())}: ${AssetCacheManager.formatBytes(stat.bytesUsed)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurface,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CacheBudgetAndLocationControls(
    host: ViewerHost,
    overview: CacheOverview,
    isCacheBusy: Boolean,
    limitMb: Int,
    sliderMb: Int,
    onSliderMbChange: (Int) -> Unit,
    onRequestExternalLocation: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    var inputInGb by remember { mutableStateOf(true) }
    var limitInput by remember(limitMb, inputInGb) {
        mutableStateOf(CacheLimitInputCodec.formatForInput(limitMb, inputInGb))
    }
    val parsedInputMb =
        remember(limitInput, inputInGb) {
            CacheLimitInputCodec.parseToMb(limitInput, inputInGb)
        }
    val inputInvalid = limitInput.isNotBlank() && parsedInputMb == null
    val totalLimitBytes = sliderMb.toLong() * AssetCacheManager.BYTES_PER_MIB
    val applyTypedLimit: () -> Unit = {
        parsedInputMb?.let { targetMb ->
            onSliderMbChange(targetMb)
            host.setCacheTotalLimitMb(targetMb)
            limitInput = CacheLimitInputCodec.formatForInput(targetMb, inputInGb)
            keyboard?.hide()
        }
    }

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
        label = stringResource(R.string.settings_cache_max_total_limit_label),
        value = mbToSliderPosition(sliderMb).coerceIn(0f, 1f),
        onValueChange = { pos ->
            val nextMb = sliderPositionToMb(pos)
            onSliderMbChange(nextMb)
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
                    if (inputInGb) {
                        stringResource(R.string.settings_cache_limit_input_gb)
                    } else {
                        stringResource(R.string.settings_cache_limit_input_mb)
                    },
                )
            },
            singleLine = true,
            isError = inputInvalid,
            errorMessage = limitErrorMessage,
            supportingText = {
                Text(
                    limitErrorMessage ?: stringResource(R.string.settings_cache_limit_range_hint),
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
                    label = { Text(stringResource(R.string.settings_cache_unit_gb)) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("settings_cache_unit_gb"),
                )
                ThemedChip(
                    selected = !inputInGb,
                    onClick = {
                        inputInGb = false
                        limitInput = CacheLimitInputCodec.formatForInput(sliderMb, false)
                    },
                    label = { Text(stringResource(R.string.settings_cache_unit_mb)) },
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
        for (presetMb in CACHE_PRESETS_MB) {
            ThemedHudChip(
                label = cachePresetLabel(presetMb),
                selected = sliderMb == presetMb,
                role = Role.RadioButton,
                onClick = {
                    onSliderMbChange(presetMb)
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
            stringResource(R.string.settings_cache_external_unavailable)
        } else if (overview.externalLocation) {
            stringResource(R.string.settings_cache_external_enabled)
        } else {
            stringResource(R.string.settings_cache_internal_dir)
        },
        checked = overview.externalLocation,
        enabled = host.hasExternalCacheDir && !isCacheBusy,
        onCheckedChange = onRequestExternalLocation,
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
}

@Composable
private fun CachePurgeActionRow(
    isCacheBusy: Boolean,
    onClearCurrentGrid: () -> Unit,
    onClearAllGrids: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemedButton(
            onClick = onClearCurrentGrid,
            enabled = !isCacheBusy,
            modifier =
            Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("settings_cache_clear_current_grid"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(Icons.Filled.DeleteSweep, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.settings_cache_settings_clear_current_grid))
        }
        ThemedButton(
            onClick = onClearAllGrids,
            enabled = !isCacheBusy,
            modifier =
            Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("settings_cache_clear_all"),
            variant = ThemedButtonVariant.OUTLINED,
        ) {
            Icon(Icons.Filled.DeleteSweep, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.settings_cache_settings_clear_all_grids))
        }
    }
}

@Composable
private fun CacheCachedGridsPanel(
    host: ViewerHost,
    overview: CacheOverview,
    storageAccent: Color,
    isCacheBusy: Boolean,
    onRequestClearGrid: (GridCacheSummary) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val customGrids by host.customGrids.collectAsState()
    val gridCount = overview.gridEntries.size
    val totalGridBytes = overview.gridEntries.sumOf { it.bytesUsed.coerceAtLeast(0L) }
    val totalReclaimableGridBytes = overview.gridEntries.sumOf { it.reclaimableBytes.coerceAtLeast(0L) }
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
            val shareRatio = if (totalReclaimableGridBytes > 0L) {
                (entry.reclaimableBytes.toFloat() / totalReclaimableGridBytes.toFloat()).coerceIn(0f, 1f)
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
                            contentDescription = stringResource(R.string.settings_cache_grid_share_cd, gridLabel),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = AssetCacheManager.formatBytes(entry.reclaimableBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_cache_grid_size_${entry.gridKey}"),
                        )
                    }
                    if (entry.preservedBytes > 0L) {
                        Text(
                            text = stringResource(
                                R.string.settings_cache_cached_grids_preserved_label,
                                AssetCacheManager.formatBytes(entry.preservedBytes),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_cache_grid_preserved_${entry.gridKey}"),
                        )
                    }
                }
                ThemedButton(
                    onClick = { onRequestClearGrid(entry) },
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

@Composable
private fun CacheSharedAppStoragePanel(
    overview: CacheOverview,
    storageAccent: Color,
) {
    val cs = MaterialTheme.colorScheme
    val sharedRows = overview.sharedExternalContributorBytes.entries.map { (contributorId, bytes) ->
        Triple(
            contributorId,
            sharedContributorLabel(contributorId),
            bytes.coerceAtLeast(0L),
        )
    }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CacheBackgroundMaintenancePanel(
    host: ViewerHost,
    overview: CacheOverview,
    storageAccent: Color,
    isCacheBusy: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    val autoPurgeEnabled by host.cacheAutoPurgeEnabled.collectAsState()
    val minFreeMb by host.cacheMinFreeDiskMb.collectAsState()
    val bgTelemetry by host.backgroundCacheTelemetry.collectAsState()
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current

    ThemedToolPanel(
        title = stringResource(R.string.settings_cache_bg_panel_title),
        subtitle =
        if (autoPurgeEnabled) {
            pluralStringResource(
                R.plurals.settings_cache_bg_panel_subtitle_active,
                bgTelemetry.avatarAssetsPrefetched.toInt(),
                bgTelemetry.avatarAssetsPrefetched,
            )
        } else {
            stringResource(R.string.settings_cache_bg_panel_subtitle_paused)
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
            for (presetMb in MIN_FREE_DISK_PRESETS_MB) {
                ThemedHudChip(
                    label = cachePresetLabel(presetMb),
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
                stringResource(
                    R.string.settings_cache_disk_pressure_low,
                    AssetCacheManager.formatBytes(overview.freeDiskBytes),
                )
            } else {
                stringResource(
                    R.string.settings_cache_disk_pressure_healthy,
                    AssetCacheManager.formatBytes(overview.freeDiskBytes),
                )
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (overview.diskPressureActive) cs.error else cs.onSurfaceVariant,
            modifier = Modifier.testTag("settings_cache_disk_pressure_status"),
        )
        val bgWritesLabel =
            stringResource(R.string.settings_cache_bg_writes, bgTelemetry.completedWrites)
        val bgGltfLabel =
            if (bgTelemetry.gltfAssetsCached > 0L) {
                stringResource(R.string.settings_cache_bg_gltf_cached, bgTelemetry.gltfAssetsCached)
            } else {
                ""
            }
        val bgQueuedLabel =
            if (bgTelemetry.pendingWrites > 0) {
                pluralStringResource(
                    R.plurals.settings_cache_bg_queued,
                    bgTelemetry.pendingWrites,
                    bgTelemetry.pendingWrites,
                )
            } else {
                ""
            }
        val bgSummary =
            buildString {
                append(bgWritesLabel)
                if (bgTelemetry.bytesWrittenInBackground > 0L) {
                    append(" (${AssetCacheManager.formatBytes(bgTelemetry.bytesWrittenInBackground)})")
                }
                append(bgGltfLabel)
                append(bgQueuedLabel)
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
}

@Composable
private fun CachePerBucketStoragePanel(
    host: ViewerHost,
    overview: CacheOverview,
    isCacheBusy: Boolean,
    onRequestClearBucket: (CacheBucket) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ThemedToolPanel(
        title = stringResource(R.string.settings_cache_buckets_panel_title),
        subtitle = stringResource(R.string.settings_cache_buckets_panel_subtitle),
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
                        title = stringResource(bucket.labelRes()),
                        summary = stringResource(bucket.descriptionRes()),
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
                        onClick = { onRequestClearBucket(bucket) },
                        enabled = !isCacheBusy,
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("settings_cache_clear_${bucket.dirName}"),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Text(stringResource(R.string.settings_cache_settings_clear))
                    }
                }
                ThemedLinearTrack(
                    progress = bucketRatio,
                    fillColor = bucketColor,
                    height = 6.dp,
                    contentDescription = stringResource(R.string.settings_cache_bucket_usage_cd, stringResource(bucket.labelRes())),
                )
                val bucketDisabledLabel = stringResource(R.string.settings_cache_bucket_disabled)
                val bucketItemsLabel =
                    if (bucketStat.entryCount > 0) {
                        pluralStringResource(
                            R.plurals.settings_cache_bucket_items,
                            bucketStat.entryCount,
                            bucketStat.entryCount,
                        )
                    } else {
                        ""
                    }
                val bucketHitsMissesLabel =
                    if (bucketStat.hits + bucketStat.misses > 0L) {
                        pluralStringResource(
                            R.plurals.settings_cache_bucket_hits_misses,
                            bucketStat.hits.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                            bucketStat.hits,
                            bucketStat.misses,
                        )
                    } else {
                        ""
                    }
                val statsLine = buildString {
                    append(AssetCacheManager.formatBytes(bucketStat.bytesUsed))
                    append(" / ")
                    append(
                        if (bucketStat.enabled) {
                            AssetCacheManager.formatBytes(bucketStat.limitBytes)
                        } else {
                            bucketDisabledLabel
                        },
                    )
                    append(bucketItemsLabel)
                    append(bucketHitsMissesLabel)
                }
                Text(
                    statsLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CacheSavedPasswordsCard(
    savedPwdCount: Int,
    onRequestClearPasswords: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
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
                    stringResource(R.string.settings_cache_no_passwords_saved)
                } else {
                    pluralStringResource(R.plurals.settings_cache_encrypted_passwords_stored, savedPwdCount, savedPwdCount)
                },
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            ThemedButton(
                enabled = savedPwdCount > 0,
                onClick = onRequestClearPasswords,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_clear_saved_passwords"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Icon(Icons.Filled.LockReset, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.settings_cache_settings_clear_all_saved_passwords, savedPwdCount))
            }
        }
    }
}
