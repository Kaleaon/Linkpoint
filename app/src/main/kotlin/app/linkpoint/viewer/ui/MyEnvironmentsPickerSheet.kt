package app.linkpoint.viewer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Water
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.env.EnvironmentSettingsKind
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class MyEnvironmentsFilter {
    ALL,
    SKY,
    WATER,
    DAY_CYCLE,
}

/**
 * Reusable bottom sheet for browsing, searching, filtering, and applying inventory EEP Settings
 * assets (`AssetType = 56`, including `AT_LINK` items) from Phototools, Quick Prefs, and the EEP
 * Editor without leaving the 3D viewport.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyEnvironmentsPickerSheet(
    host: ViewerHost,
    onDismiss: () -> Unit,
    onSelectItem: (suspend (InventoryItem) -> Unit)? = null,
    showUseSharedButton: Boolean = true,
) {
    val inv by host.session.inventory.collectAsState()
    val skyState by host.phototoolsSkyState.collectAsState()
    val fixedSkyAssetId by host.session.fixedSkyAssetId.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val envLockedByRlva = remember(rlvaEnabled, rlvaRestrictions) {
        rlvaEnabled && !host.session.rlva.canSetEnvironment()
    }
    val cacheRevision by host.session.settingsAssets.completionRevision.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    var query by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(MyEnvironmentsFilter.ALL) }
    var loadingItemId by remember { mutableStateOf<java.util.UUID?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val allSettingsItems = remember(inv, query) {
        InventoryActionLogic.collectSettingsItems(inv, query = query)
    }
    val visibleItems = remember(allSettingsItems, activeFilter, inv, cacheRevision) {
        allSettingsItems.filter { item ->
            val resolved = inv.resolveItem(item)
            val cached = resolved.assetId?.let { host.session.settingsAssets.peek(it) }
            val kind = InventoryActionLogic.inferSettingsKind(resolved, cached)
            when (activeFilter) {
                MyEnvironmentsFilter.ALL -> true
                MyEnvironmentsFilter.SKY -> kind == EnvironmentSettingsKind.SKY
                MyEnvironmentsFilter.WATER -> kind == EnvironmentSettingsKind.WATER
                MyEnvironmentsFilter.DAY_CYCLE -> kind == EnvironmentSettingsKind.DAY_CYCLE
            }
        }
    }

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = stringResource(R.string.my_environments_title),
        modifier = Modifier.testTag("my_environments_picker_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.my_environments_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.my_environments_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }

            if (envLockedByRlva) {
                Text(
                    text = stringResource(R.string.world_phototools_sky_env_locked_rlva),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.tertiary,
                    modifier = Modifier.testTag("my_environments_rlva_locked"),
                )
            }

            ThemedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.my_environments_search_label)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("my_environments_search"),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val filterChips = listOf(
                    MyEnvironmentsFilter.ALL to R.string.my_environments_filter_all,
                    MyEnvironmentsFilter.SKY to R.string.my_environments_filter_sky,
                    MyEnvironmentsFilter.WATER to R.string.my_environments_filter_water,
                    MyEnvironmentsFilter.DAY_CYCLE to R.string.my_environments_filter_day_cycle,
                )
                for ((filter, labelRes) in filterChips) {
                    val selected = activeFilter == filter
                    ThemedChip(
                        selected = selected,
                        onClick = { activeFilter = filter },
                        label = { Text(stringResource(labelRes)) },
                        leadingIcon = if (selected && filter != MyEnvironmentsFilter.ALL) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("my_environments_filter_${filter.name.lowercase()}"),
                    )
                }
            }

            if (loadingItemId != null) {
                LinkpointLoadingState(
                    label = stringResource(R.string.my_environments_loading),
                    layout = LinkpointLoadingLayout.Inline,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("my_environments_loading"),
                )
            }

            errorText?.let { err ->
                Text(
                    text = err,
                    color = cs.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("my_environments_error"),
                )
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))

            if (visibleItems.isEmpty()) {
                Text(
                    text = stringResource(R.string.my_environments_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .padding(vertical = 16.dp)
                        .testTag("my_environments_empty"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("my_environments_list"),
                ) {
                    items(visibleItems, key = { it.id.toString() }) { item ->
                        val resolved = inv.resolveItem(item)
                        val cached = resolved.assetId?.let { host.session.settingsAssets.peek(it) }
                        val kind = InventoryActionLogic.inferSettingsKind(resolved, cached)
                        val isActive = resolved.assetId != null &&
                            (skyState.activeAssetId == resolved.assetId || fixedSkyAssetId == resolved.assetId)
                        val kindIcon = when (kind) {
                            EnvironmentSettingsKind.SKY -> Icons.Filled.WbSunny
                            EnvironmentSettingsKind.WATER -> Icons.Filled.Water
                            EnvironmentSettingsKind.DAY_CYCLE -> Icons.Filled.Schedule
                        }
                        val kindLabel = when (kind) {
                            EnvironmentSettingsKind.SKY -> stringResource(R.string.my_environments_filter_sky)
                            EnvironmentSettingsKind.WATER -> stringResource(R.string.my_environments_filter_water)
                            EnvironmentSettingsKind.DAY_CYCLE -> stringResource(R.string.my_environments_filter_day_cycle)
                        }
                        val breadcrumb = inv.folderBreadcrumb(item.parentId)
                        val missingAssetIdMsg = stringResource(R.string.my_environments_missing_asset_id)

                        SafeListItem(
                            headlineContent = {
                                Text(
                                    text = item.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isActive) cs.primary else cs.onSurface,
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = "$kindLabel · $breadcrumb",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = cs.onSurfaceVariant,
                                )
                            },
                            leadingContent = {
                                Icon(
                                    imageVector = kindIcon,
                                    contentDescription = null,
                                    tint = if (isActive) cs.primary else cs.onSurfaceVariant,
                                )
                            },
                            trailingContent = if (isActive) {
                                {
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = cs.primaryContainer.copy(alpha = 0.25f),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = cs.primary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = stringResource(R.string.my_environments_active_badge),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.primary,
                                            )
                                        }
                                    }
                                }
                            } else {
                                null
                            },
                            containerColor = if (isActive) {
                                cs.primaryContainer.copy(alpha = 0.14f)
                            } else {
                                Color.Transparent
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable(
                                    enabled = !envLockedByRlva && loadingItemId == null,
                                    role = Role.Button,
                                ) {
                                    if (envLockedByRlva) return@clickable
                                    if (resolved.assetId == null) {
                                        errorText = missingAssetIdMsg
                                        return@clickable
                                    }
                                    errorText = null
                                    loadingItemId = item.id
                                    scope.launch {
                                        try {
                                            if (onSelectItem != null) {
                                                onSelectItem(resolved)
                                            } else {
                                                val _ = host.applyInventorySettingsLocally(item)
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            errorText = e.message ?: "Failed to load Settings asset"
                                        } finally {
                                            loadingItemId = null
                                        }
                                    }
                                }
                                .testTag("my_environments_item_${item.id}"),
                        )
                    }
                }
            }

            if (showUseSharedButton) {
                ThemedButton(
                    onClick = {
                        if (envLockedByRlva) return@ThemedButton
                        errorText = null
                        host.useSharedEnvironment()
                    },
                    enabled = !envLockedByRlva && loadingItemId == null,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("my_environments_use_shared"),
                ) {
                    Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.my_environments_use_shared))
                }
            }
        }
    }
}
