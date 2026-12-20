package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ScopedSoundPreviewEffect
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedTextField
import java.time.ZoneId
import java.util.Locale

private enum class BlacklistScopeFilter {
    ALL,
    TEMPORARY,
    PERMANENT,
}

internal data class BlacklistDisplayRow(
    val entry: AssetBlacklistEntry,
    val isPermanent: Boolean,
)

internal fun formatBlacklistTimestamp(
    timestampMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = if (timestampMs <= 0L) {
    "—"
} else {
    runCatching {
        LocaleFormatters.formatLocalizedDateTime(
            timestampMs = timestampMs,
            zoneId = zoneId,
            locale = locale,
        )
    }.getOrDefault("—")
}

/**
 * Firestorm-aligned Asset Blacklist manager wired into [MoreScreens] and the `"blacklist"` panel
 * slot in [app.linkpoint.viewer.layout.LpLayoutModel]. Lets residents inspect, search, filter, and
 * restore temporarily derendered or permanently blacklisted objects, avatars, textures, and sounds.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssetBlacklistScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val snapshot by host.assetBlacklist.collectAsState()
    val previewingSoundId by host.inventorySoundPreview.playingSoundId.collectAsState()
    ScopedSoundPreviewEffect(previewController = host.inventorySoundPreview)
    var scopeFilter by rememberSaveable { mutableStateOf(BlacklistScopeFilter.ALL) }
    var typeFilter by rememberSaveable { mutableStateOf<AssetBlacklistType?>(null) }
    var search by rememberSaveable { mutableStateOf("") }

    val allRows =
        remember(snapshot) {
            buildList(snapshot.temporaryEntries.size + snapshot.permanentEntries.size) {
                snapshot.temporaryEntries.forEach { add(BlacklistDisplayRow(it, isPermanent = false)) }
                snapshot.permanentEntries.forEach { add(BlacklistDisplayRow(it, isPermanent = true)) }
            }.sortedByDescending { it.entry.timestampMs }
        }

    val context = LocalContext.current
    val filtered =
        remember(allRows, scopeFilter, typeFilter, search, context) {
            val q = search.trim().lowercase()
            allRows.filter { row ->
                val scopeOk =
                    when (scopeFilter) {
                        BlacklistScopeFilter.ALL -> true
                        BlacklistScopeFilter.TEMPORARY -> !row.isPermanent
                        BlacklistScopeFilter.PERMANENT -> row.isPermanent
                    }
                val typeOk = typeFilter == null || row.entry.type == typeFilter
                val queryOk =
                    q.isEmpty() ||
                        row.entry.name.lowercase().contains(q) ||
                        row.entry.id.toString().lowercase().contains(q) ||
                        row.entry.regionName.lowercase().contains(q) ||
                        context.getString(row.entry.type.labelRes()).lowercase().contains(q)
                scopeOk && typeOk && queryOk
            }
        }

    ResponsiveScreenContainer(
        modifier = modifier.fillMaxSize(),
        contentModifier = Modifier.testTag("asset_blacklist_screen"),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val temporarySummary =
                        pluralStringResource(
                            R.plurals.blacklist_summary_temporary_count,
                            snapshot.temporaryEntries.size,
                            snapshot.temporaryEntries.size,
                        )
                    val permanentSummary =
                        pluralStringResource(
                            R.plurals.blacklist_summary_permanent_count,
                            snapshot.permanentEntries.size,
                            snapshot.permanentEntries.size,
                        )
                    Text(
                        text =
                        stringResource(
                            R.string.blacklist_summary_counts,
                            temporarySummary,
                            permanentSummary,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("blacklist_summary_counts"),
                    )
                    Spacer(Modifier.weight(1f))
                    if (snapshot.temporaryEntries.isNotEmpty()) {
                        ThemedButton(
                            onClick = { host.clearTemporaryDerenders() },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("blacklist_clear_temp_button"),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.blacklist_clear_temporary))
                        }
                    }
                }
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedChip(
                        selected = scopeFilter == BlacklistScopeFilter.ALL,
                        onClick = { scopeFilter = BlacklistScopeFilter.ALL },
                        label = { Text(stringResource(R.string.blacklist_filter_all)) },
                        modifier = Modifier.testTag("blacklist_scope_all"),
                    )
                    ThemedChip(
                        selected = scopeFilter == BlacklistScopeFilter.TEMPORARY,
                        onClick = { scopeFilter = BlacklistScopeFilter.TEMPORARY },
                        label = { Text(stringResource(R.string.blacklist_filter_temporary)) },
                        modifier = Modifier.testTag("blacklist_scope_temporary"),
                    )
                    ThemedChip(
                        selected = scopeFilter == BlacklistScopeFilter.PERMANENT,
                        onClick = { scopeFilter = BlacklistScopeFilter.PERMANENT },
                        label = { Text(stringResource(R.string.blacklist_filter_permanent)) },
                        modifier = Modifier.testTag("blacklist_scope_permanent"),
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ThemedChip(
                        selected = typeFilter == null,
                        onClick = { typeFilter = null },
                        label = { Text(stringResource(R.string.blacklist_type_all)) },
                        modifier = Modifier.testTag("blacklist_type_all"),
                    )
                    for (t in AssetBlacklistType.entries) {
                        ThemedChip(
                            selected = typeFilter == t,
                            onClick = { typeFilter = t },
                            label = { Text(stringResource(t.labelRes())) },
                            modifier = Modifier.testTag("blacklist_type_${t.wireKey}"),
                        )
                    }
                }
                ThemedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text(stringResource(R.string.blacklist_search_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("blacklist_search_input"),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (filtered.isEmpty()) {
                LinkpointStateBlock(
                    message = if (allRows.isEmpty()) {
                        stringResource(R.string.blacklist_empty)
                    } else {
                        stringResource(R.string.blacklist_empty_filtered)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(
                        filtered,
                        key = { row -> "${if (row.isPermanent) "perm" else "temp"}:${row.entry.id}" },
                    ) { row ->
                        val entry = row.entry
                        val displayName =
                            entry.name.ifBlank {
                                host.session.knownName(entry.id) ?: "—"
                            }
                        val scopeLabel =
                            if (row.isPermanent) {
                                stringResource(R.string.blacklist_scope_permanent)
                            } else {
                                stringResource(R.string.blacklist_scope_temporary)
                            }
                        val regionLabel = entry.regionName.ifBlank { "—" }
                        val timeLabel = formatBlacklistTimestamp(entry.timestampMs)
                        val detail = "${stringResource(entry.type.labelRes())} · $scopeLabel · $regionLabel · $timeLabel"
                        SafeListItem(
                            headlineContent = {
                                Text(displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = entry.id.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            trailingContent = {
                                if (entry.type == AssetBlacklistType.SOUND) {
                                    val isPreviewing = previewingSoundId == entry.id
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ThemedButton(
                                            onClick = {
                                                if (isPreviewing) {
                                                    host.inventorySoundPreview.stop()
                                                } else {
                                                    host.sounds.request(entry.id)
                                                    val _ = host.inventorySoundPreview.play(entry.id)
                                                }
                                            },
                                            modifier =
                                            Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag(
                                                    if (isPreviewing) {
                                                        "blacklist_stop_sound_${entry.id}"
                                                    } else {
                                                        "blacklist_play_sound_${entry.id}"
                                                    },
                                                ),
                                            variant =
                                            if (isPreviewing) {
                                                ThemedButtonVariant.PRIMARY
                                            } else {
                                                ThemedButtonVariant.OUTLINED
                                            },
                                            playInteractionSound = false,
                                        ) {
                                            Icon(
                                                imageVector =
                                                if (isPreviewing) {
                                                    Icons.Filled.Stop
                                                } else {
                                                    Icons.Filled.PlayArrow
                                                },
                                                contentDescription = null,
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                stringResource(
                                                    if (isPreviewing) {
                                                        R.string.blacklist_stop_sound
                                                    } else {
                                                        R.string.blacklist_play_sound
                                                    },
                                                ),
                                            )
                                        }
                                        ThemedButton(
                                            onClick = {
                                                if (isPreviewing) {
                                                    host.inventorySoundPreview.stop()
                                                }
                                                val _ = host.removeFromAssetBlacklist(entry.id)
                                            },
                                            modifier =
                                            Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("blacklist_restore_${entry.id}"),
                                            variant = ThemedButtonVariant.OUTLINED,
                                        ) {
                                            Text(stringResource(R.string.blacklist_restore))
                                        }
                                    }
                                } else {
                                    ThemedButton(
                                        onClick = {
                                            val _ = host.removeFromAssetBlacklist(entry.id)
                                        },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("blacklist_restore_${entry.id}"),
                                        variant = ThemedButtonVariant.OUTLINED,
                                    ) {
                                        Text(stringResource(R.string.blacklist_restore))
                                    }
                                }
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}
