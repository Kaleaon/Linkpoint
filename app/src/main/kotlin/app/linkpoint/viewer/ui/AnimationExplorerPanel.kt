package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.viewer.R
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.ThemedToolPanelCollapseButton
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException

/**
 * Docked **Animation Explorer** panel (`WorldToolPresentationMode.DOCKED_VIEWPORT`) providing
 * Firestorm-parity inspection and targeted recovery of active and recent self-avatar animations
 * while keeping the live 3D avatar viewport visible above.
 */
@Composable
fun AnimationExplorerPanel(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    collapsedOverride: Boolean? = null,
    onToggleCollapsedOverride: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val objectProperties by host.session.objectProperties.collectAsState()
    val objectOwners by host.session.objectOwners.collectAsState()
    val avatarNames by host.session.avatarNames.collectAsState()
    val blacklistSnapshot by host.assetBlacklist.collectAsState()

    var selectedTab by rememberSaveable { mutableStateOf(AnimationExplorerTab.ACTIVE) }
    var hideOwned by rememberSaveable { mutableStateOf(false) }
    var expandedRowKey by rememberSaveable { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var priorityRevision by remember { mutableIntStateOf(0) }
    var localCollapsed by rememberSaveable { mutableStateOf(false) }
    val collapsed = collapsedOverride ?: localCollapsed
    val toggleCollapsed: () -> Unit = {
        if (onToggleCollapsedOverride != null) {
            onToggleCollapsedOverride()
        } else {
            localCollapsed = !localCollapsed
        }
    }

    val context = LocalContext.current
    val unknownSourceLabel = stringResource(R.string.world_animation_explorer_unknown_source)
    val previewingTemplate = stringResource(R.string.world_animation_explorer_status_previewing)
    val previewStoppedMsg = stringResource(R.string.world_animation_explorer_status_preview_stopped)
    val stoppedTemplate = stringResource(R.string.world_animation_explorer_status_stopped)
    val revokedTemplate = stringResource(R.string.world_animation_explorer_status_revoked)
    val blacklistedTemplate = stringResource(R.string.world_animation_explorer_status_blacklisted)

    val selfId = host.session.selfId ?: Messages.NULL_UUID
    val recentEntries = remember(appearanceRevision, selfId) {
        host.session.recentSelfAnimations()
    }
    val activePreviewAnimId = remember(appearanceRevision, selfId) {
        if (selfId != Messages.NULL_UUID) {
            host.session.scene.localPreviewAnimation(selfId)
        } else {
            null
        }
    }

    // Request missing object/avatar metadata and animation headers for priority display when connected
    LaunchedEffect(isConnected, recentEntries) {
        if (!isConnected || recentEntries.isEmpty()) return@LaunchedEffect
        val sourceIds = recentEntries.mapNotNull { it.sourceObjectId }.distinct()
        if (sourceIds.isNotEmpty()) {
            host.session.requestAnimationSourceMetadata(sourceIds)
        }
        val missingAnims = recentEntries
            .asSequence()
            .map { it.animationId }
            .distinct()
            .filter { host.animations.peek(it) == null }
            .take(16)
            .toList()
        var decodedAny = false
        for (animId in missingAnims) {
            val deferred = host.animations.request(animId) ?: continue
            val result = try {
                deferred.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (result?.isSuccess == true) {
                decodedAny = true
            }
        }
        if (decodedAny) {
            priorityRevision++
        }
    }

    // Clear any local preview overlay when closing Animation Explorer
    DisposableEffect(host) {
        onDispose {
            host.clearLocalPreviewAnimationForSelf()
        }
    }

    val allRows = remember(
        recentEntries,
        selfId,
        objectProperties,
        objectOwners,
        avatarNames,
        activePreviewAnimId,
        blacklistSnapshot,
        priorityRevision,
        unknownSourceLabel,
    ) {
        AnimationExplorerLogic.buildRows(
            entries = recentEntries,
            selfId = selfId,
            scene = host.session.scene,
            objectProperties = objectProperties,
            objectOwners = objectOwners,
            avatarNames = avatarNames,
            activePreviewAnimId = activePreviewAnimId,
            blacklistedIds = blacklistSnapshot.allIds,
            priorityLookup = { animId -> host.animations.peek(animId)?.basePriority },
            unknownSourceLabel = unknownSourceLabel,
        )
    }

    val nowMs = remember(appearanceRevision, selectedTab, hideOwned) { System.currentTimeMillis() }

    AnimationExplorerPanelContent(
        rows = allRows,
        isConnected = isConnected,
        selectedTab = selectedTab,
        onSelectTab = { selectedTab = it },
        hideOwned = hideOwned,
        onToggleHideOwned = { hideOwned = it },
        expandedRowKey = expandedRowKey,
        onToggleExpandRow = { key ->
            expandedRowKey = if (expandedRowKey == key) null else key
        },
        statusMessage = statusMessage,
        nowMs = nowMs,
        collapsed = collapsed,
        onToggleCollapsed = toggleCollapsed,
        embeddedInSheet = embeddedInSheet,
        onClose = {
            host.clearLocalPreviewAnimationForSelf()
            onClose()
        },
        onPreview = { row ->
            val started = host.toggleLocalPreviewAnimation(row.animationId)
            statusMessage = if (started) {
                previewingTemplate.format(row.sourceName)
            } else {
                previewStoppedMsg
            }
        },
        onStop = { row ->
            val res = host.stopSingleAnimationForExplorer(row.animationId)
            statusMessage = if (res.success) {
                stoppedTemplate.format(row.sourceName)
            } else {
                res.formatLocalized(context)
            }
        },
        onStopAndRevoke = { row ->
            val res = host.stopAndRevokeAnimationSourceForExplorer(
                animationId = row.animationId,
                sourceObjectId = row.sourceObjectId,
            )
            statusMessage = if (res.success && res.revokedObjects > 0) {
                revokedTemplate.format(row.sourceName)
            } else if (res.success) {
                stoppedTemplate.format(row.sourceName)
            } else {
                res.formatLocalized(context)
            }
        },
        onBlacklist = { row ->
            val sourceId = row.sourceObjectId
            if (sourceId != null) {
                val type = if (row.isSourceAvatar) {
                    AssetBlacklistType.AVATAR
                } else {
                    AssetBlacklistType.OBJECT
                }
                val added = host.blacklistAnimationSource(
                    sourceObjectId = sourceId,
                    sourceName = row.sourceName,
                    type = type,
                )
                if (added) {
                    statusMessage = blacklistedTemplate.format(row.sourceName)
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun AnimationExplorerPanelContent(
    rows: List<AnimationExplorerRow>,
    isConnected: Boolean,
    selectedTab: AnimationExplorerTab,
    onSelectTab: (AnimationExplorerTab) -> Unit,
    hideOwned: Boolean,
    onToggleHideOwned: (Boolean) -> Unit,
    expandedRowKey: String?,
    onToggleExpandRow: (String) -> Unit,
    statusMessage: String?,
    nowMs: Long,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    embeddedInSheet: Boolean,
    onClose: () -> Unit,
    onPreview: (AnimationExplorerRow) -> Unit,
    onStop: (AnimationExplorerRow) -> Unit,
    onStopAndRevoke: (AnimationExplorerRow) -> Unit,
    onBlacklist: (AnimationExplorerRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val offlineBanner = stringResource(R.string.world_animation_explorer_offline_hint)
    val activeCount = remember(rows, hideOwned) {
        AnimationExplorerLogic.filterRows(rows, AnimationExplorerTab.ACTIVE, hideOwned).size
    }
    val recentCount = remember(rows, hideOwned) {
        AnimationExplorerLogic.filterRows(rows, AnimationExplorerTab.RECENT, hideOwned).size
    }
    val activeTabLabel = stringResource(R.string.world_animation_explorer_tab_active, activeCount)
    val recentTabLabel = stringResource(R.string.world_animation_explorer_tab_recent, recentCount)
    val tabs = remember(activeTabLabel, recentTabLabel) {
        listOf(
            SubViewEntry(id = TAB_ACTIVE_ID, label = activeTabLabel),
            SubViewEntry(id = TAB_RECENT_ID, label = recentTabLabel),
        )
    }
    val selectedTabId = if (selectedTab == AnimationExplorerTab.ACTIVE) TAB_ACTIVE_ID else TAB_RECENT_ID
    val visibleRows = remember(rows, selectedTab, hideOwned) {
        AnimationExplorerLogic.filterRows(rows, selectedTab, hideOwned)
    }

    ThemedToolPanel(
        title = stringResource(R.string.world_animation_explorer_title),
        accentColor = cs.primary,
        onClose = onClose,
        closeTestTag = "animation_explorer_close_button",
        closeContentDescription = stringResource(R.string.world_animation_explorer_close_cd),
        showBody = !collapsed,
        scrollableBody = false,
        embeddedInSheet = embeddedInSheet,
        bodyPaddingOverride = PaddingValues(0.dp),
        bodySpacingOverride = 0.dp,
        headerActions = {
            ThemedToolPanelCollapseButton(
                collapsed = collapsed,
                onToggle = onToggleCollapsed,
                testTag = "animation_explorer_collapse_button",
            )
        },
        modifier = modifier.testTag("animation_explorer_panel"),
    ) {
        // Segmented Active/Recent tabs + dedicated Hide owned switch row so narrow screens never clip
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .testTag("animation_explorer_tabs"),
        ) {
            ThemedSegmentedSubViewBar(
                entries = tabs,
                selectedId = selectedTabId,
                onSelect = { id ->
                    onSelectTab(
                        if (id == TAB_RECENT_ID) {
                            AnimationExplorerTab.RECENT
                        } else {
                            AnimationExplorerTab.ACTIVE
                        },
                    )
                },
                hideOnLcars = false,
                scrollable = false,
                testTagProvider = { "animation_explorer_tab_${it.id}" },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ThemedSwitchRow(
            title = stringResource(R.string.world_animation_explorer_hide_owned),
            checked = hideOwned,
            onCheckedChange = onToggleHideOwned,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .testTag("animation_explorer_hide_owned_toggle"),
        )

        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))

        // Scrollable list of animation rows
        if (visibleRows.isEmpty()) {
            LinkpointStateBlock(
                message = if (selectedTab == AnimationExplorerTab.ACTIVE) {
                    stringResource(R.string.world_animation_explorer_empty_active)
                } else {
                    stringResource(R.string.world_animation_explorer_empty_recent)
                },
                kind = StateBlockKind.EMPTY,
                scrollable = false,
                modifier = Modifier.testTag("animation_explorer_empty"),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .testTag("animation_explorer_list"),
            ) {
                items(items = visibleRows, key = { it.key }) { row ->
                    val isExpanded = expandedRowKey == row.key
                    AnimationExplorerRowItem(
                        row = row,
                        nowMs = nowMs,
                        isConnected = isConnected,
                        expanded = isExpanded,
                        onToggleExpand = { onToggleExpandRow(row.key) },
                        onPreview = { onPreview(row) },
                        onStop = { onStop(row) },
                        onStopAndRevoke = { onStopAndRevoke(row) },
                        onBlacklist = { onBlacklist(row) },
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                }
            }
        }

        // Bottom polite status bar
        val displayStatus = statusMessage ?: if (!isConnected) offlineBanner else null
        if (displayStatus != null) {
            Surface(
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = cs.outlineVariant)
                    Text(
                        text = displayStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!isConnected && statusMessage == null) cs.error else cs.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .linkpointPoliteStatus()
                            .testTag("animation_explorer_status"),
                    )
                }
            }
        }
    }
}

private const val TAB_ACTIVE_ID = "active"
private const val TAB_RECENT_ID = "recent"

@Composable
private fun AnimationExplorerRowItem(
    row: AnimationExplorerRow,
    nowMs: Long,
    isConnected: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onPreview: () -> Unit,
    onStop: () -> Unit,
    onStopAndRevoke: () -> Unit,
    onBlacklist: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val expandedStateLabel = stringResource(R.string.world_action_accordion_expanded)
    val collapsedStateLabel = stringResource(R.string.world_action_accordion_collapsed)
    val expandDetailsLabel = stringResource(R.string.world_sound_explorer_expand_details)
    val collapseDetailsLabel = stringResource(R.string.world_sound_explorer_collapse_details)
    val statusWord = if (row.active) {
        stringResource(R.string.world_animation_explorer_state_playing)
    } else {
        stringResource(R.string.world_animation_explorer_state_stopped)
    }
    val priorityLabel = if (row.priority != null) {
        stringResource(R.string.world_animation_explorer_priority_value, row.priority)
    } else {
        stringResource(R.string.world_animation_explorer_priority_unknown)
    }
    val tailLabel = when {
        row.isOwnedBySelf -> stringResource(R.string.world_animation_explorer_owned_badge)
        !row.ownerName.isNullOrBlank() -> row.ownerName
        else -> AnimationExplorerLogic.formatRelativeAge(row.startedAtMs, nowMs)
    }
    val metadataLine = "$statusWord · $priorityLabel · $tailLabel"

    val rowBg = if (expanded) cs.surfaceContainerHigh.copy(alpha = 0.5f) else Color.Transparent

    val density = look.densityTokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .padding(horizontal = density.cardPadding, vertical = density.rowVerticalPadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(look.buttonShape)
                    .audioClickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) collapseDetailsLabel else expandDetailsLabel,
                        onClick = onToggleExpand,
                    )
                    .semantics(mergeDescendants = true) {
                        stateDescription = if (expanded) expandedStateLabel else collapsedStateLabel
                    }
                    .testTag("animation_explorer_row_${row.animationId}"),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = row.sourceName,
                    style = if (expanded) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    fontWeight = if (expanded) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (row.hasKnownSource) cs.onSurface else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metadataLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.hasKnownSource) cs.onSurfaceVariant else cs.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (!expanded && row.active) {
                ThemedButton(
                    onClick = onStop,
                    enabled = isConnected,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("animation_explorer_quick_stop_${row.animationId}"),
                ) {
                    Text(
                        text = stringResource(R.string.world_animation_explorer_action_stop),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (expanded) {
            val blacklistEnabled = row.canRevokeOrBlacklist && !row.isBlacklisted
            ThemedFlowActionRow(
                modifier = Modifier.padding(top = 10.dp),
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
            ) {
                ThemedButton(
                    onClick = onPreview,
                    enabled = true,
                    checked = row.isPreviewing,
                    variant = if (row.isPreviewing) {
                        ThemedButtonVariant.TONAL
                    } else {
                        ThemedButtonVariant.OUTLINED
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("animation_explorer_action_preview_${row.animationId}"),
                ) {
                    Text(
                        text = if (row.isPreviewing) {
                            stringResource(R.string.world_animation_explorer_action_preview_stop)
                        } else {
                            stringResource(R.string.world_animation_explorer_action_preview)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onStop,
                    enabled = isConnected && row.active,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("animation_explorer_action_stop_${row.animationId}"),
                ) {
                    Text(
                        text = stringResource(R.string.world_animation_explorer_action_stop),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onStopAndRevoke,
                    enabled = isConnected && row.canRevokeOrBlacklist,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("animation_explorer_action_stop_revoke_${row.animationId}"),
                ) {
                    Text(
                        text = stringResource(R.string.world_animation_explorer_action_stop_revoke),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onBlacklist,
                    enabled = blacklistEnabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    border = BorderStroke(
                        1.dp,
                        if (blacklistEnabled) cs.error.copy(alpha = 0.55f) else cs.error.copy(alpha = 0.25f),
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("animation_explorer_action_blacklist_${row.animationId}"),
                ) {
                    Text(
                        text = if (row.isBlacklisted) {
                            stringResource(R.string.world_animation_explorer_action_blacklisted)
                        } else {
                            stringResource(R.string.world_animation_explorer_action_blacklist)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
