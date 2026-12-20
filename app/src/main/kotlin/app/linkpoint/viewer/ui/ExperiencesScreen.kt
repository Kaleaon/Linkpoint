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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AgentExperienceAction
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ExperienceSummary
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.LocalPanelHeaderFocusRequester
import app.linkpoint.viewer.ui.components.ResponsiveScreenContainer
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.StatePrimitivesDefaults
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFocusableHeader
import app.linkpoint.viewer.ui.components.linkpointHeading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

internal enum class ExperienceListFilter {
    ALLOWED,
    BLOCKED,
}

internal data class ExperienceDisplayItem(
    val experienceId: UUID,
    val summary: ExperienceSummary?,
    val isAllowed: Boolean,
) {
    val displayTitle: String
        get() = summary?.name?.takeIf { it.isNotBlank() } ?: experienceId.toString()

    val displayOwner: String
        get() = summary?.ownerName?.takeIf { it.isNotBlank() } ?: "—"

    val displayDescription: String
        get() = summary?.description?.takeIf { it.isNotBlank() }.orEmpty()

    val displaySlurl: String
        get() = summary?.slurl?.takeIf { it.isNotBlank() } ?: "—"
}

internal fun filterExperienceItems(
    items: List<ExperienceDisplayItem>,
    query: String,
): List<ExperienceDisplayItem> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return items
    return items.filter { item ->
        item.displayTitle.lowercase().contains(q) ||
            item.displayOwner.lowercase().contains(q) ||
            item.experienceId.toString().lowercase().contains(q)
    }
}

/**
 * Dedicated **Experiences** management screen under `More -> World & Social`.
 *
 * Lazily syncs `AgentExperiences` on open, enriches entries via the shared session-scoped
 * `GetExperienceInfo` cache, and supports searching, inspecting details, and running
 * `Forget`, `Block`, or `Allow` actions against `UpdateAgentExperiences`.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun ExperiencesScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val coroutineScope = rememberCoroutineScope()
    val connState by host.session.state.collectAsState()
    val expState by host.session.agentExperiences.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED

    var activeFilter by rememberSaveable { mutableStateOf(ExperienceListFilter.ALLOWED) }
    var search by rememberSaveable { mutableStateOf("") }
    var actionError by remember { mutableStateOf<String?>(null) }
    var pendingExperienceId by remember { mutableStateOf<UUID?>(null) }
    var selectedExperienceId by remember { mutableStateOf<UUID?>(null) }

    // Lazy sync when opening the screen on a connected session that advertises Experience caps.
    LaunchedEffect(isConnected, expState.capabilitiesAvailable) {
        if (isConnected && expState.capabilitiesAvailable && !expState.loaded && !expState.loading) {
            val _ = host.session.refreshAgentExperiences(force = false)
        }
    }

    val allowedItems = remember(expState.allowedIds, expState.summaries) {
        expState.allowedIds.map { id ->
            ExperienceDisplayItem(
                experienceId = id,
                summary = expState.summaries[id],
                isAllowed = true,
            )
        }
    }
    val blockedItems = remember(expState.blockedIds, expState.summaries) {
        expState.blockedIds.map { id ->
            ExperienceDisplayItem(
                experienceId = id,
                summary = expState.summaries[id],
                isAllowed = false,
            )
        }
    }
    val activeItems = if (activeFilter == ExperienceListFilter.ALLOWED) allowedItems else blockedItems
    val filteredItems = remember(activeItems, search) {
        filterExperienceItems(activeItems, search)
    }

    fun triggerRefresh() {
        if (!isConnected || expState.loading) return
        actionError = null
        val _ = coroutineScope.launch {
            try {
                val res = host.session.refreshAgentExperiences(force = true)
                res.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }?.let { msg ->
                    actionError = msg
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun submitAction(experienceId: UUID, action: AgentExperienceAction) {
        if (!isConnected || !expState.canManage || pendingExperienceId != null) return
        pendingExperienceId = experienceId
        actionError = null
        val _ = coroutineScope.launch {
            try {
                val result = host.session.updateAgentExperience(experienceId, action)
                val err = result.exceptionOrNull()
                if (err != null) {
                    actionError = err.message?.takeIf { it.isNotBlank() }
                } else if (action == AgentExperienceAction.FORGET && selectedExperienceId == experienceId) {
                    selectedExperienceId = null
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                pendingExperienceId = null
            }
        }
    }

    ResponsiveScreenContainer(
        modifier = modifier.fillMaxSize(),
        contentModifier = Modifier.testTag("experiences_screen"),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
        ) {
            if (!isConnected) {
                SimulatorReconnectingBanner(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    testTag = "experiences_reconnecting_banner",
                )
            }

            if (isConnected && !expState.capabilitiesAvailable) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .testTag("experiences_unsupported_state"),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LinkpointStateBlock(
                        kind = StateBlockKind.EMPTY,
                        title = stringResource(R.string.experiences_unsupported_title),
                        message = stringResource(R.string.experiences_unsupported_body),
                        icon = Icons.Filled.Security,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                return@ResponsiveScreenContainer
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val allowedCd = pluralStringResource(R.plurals.experiences_filter_allowed_cd, allowedItems.size, allowedItems.size)
                    val blockedCd = pluralStringResource(R.plurals.experiences_filter_blocked_cd, blockedItems.size, blockedItems.size)
                    val refreshCd = stringResource(R.string.experiences_refresh_cd)
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ThemedChip(
                            selected = activeFilter == ExperienceListFilter.ALLOWED,
                            onClick = { activeFilter = ExperienceListFilter.ALLOWED },
                            label = { Text(stringResource(R.string.experiences_filter_allowed, allowedItems.size)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = allowedCd }
                                .testTag("experiences_filter_allowed"),
                        )
                        ThemedChip(
                            selected = activeFilter == ExperienceListFilter.BLOCKED,
                            onClick = { activeFilter = ExperienceListFilter.BLOCKED },
                            label = { Text(stringResource(R.string.experiences_filter_blocked, blockedItems.size)) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { contentDescription = blockedCd }
                                .testTag("experiences_filter_blocked"),
                        )
                    }
                    ThemedIconButton(
                        onClick = { triggerRefresh() },
                        enabled = isConnected && expState.capabilitiesAvailable && !expState.loading,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = refreshCd }
                            .testTag("experiences_refresh_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                        )
                    }
                }

                ThemedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text(stringResource(R.string.experiences_search_label)) },
                    trailingIcon = {
                        if (search.isNotEmpty()) {
                            ThemedIconButton(
                                onClick = { search = "" },
                                modifier = Modifier
                                    .defaultMinSize(
                                        minWidth = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                        minHeight = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                    )
                                    .testTag("experiences_search_clear_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Clear,
                                    contentDescription = stringResource(R.string.experiences_clear_search_cd),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("experiences_search_input"),
                )

                val inlineError = actionError ?: expState.error
                if (!inlineError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("experiences_error_banner"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = inlineError,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier
                                .weight(1f)
                                .linkpointAssertiveAlert(announcement = inlineError),
                        )
                        if (isConnected && expState.capabilitiesAvailable) {
                            val retryLabel = stringResource(R.string.experiences_retry)
                            ThemedButton(
                                onClick = { triggerRefresh() },
                                variant = ThemedButtonVariant.TEXT,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { contentDescription = retryLabel }
                                    .testTag("experiences_retry_button"),
                            ) {
                                Text(retryLabel)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant)

            when {
                expState.loading && !expState.loaded -> {
                    LinkpointStateBlock(
                        kind = StateBlockKind.LOADING,
                        message = stringResource(R.string.experiences_loading),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("experiences_loading_state"),
                    )
                }

                !isConnected && allowedItems.isEmpty() && blockedItems.isEmpty() -> {
                    LinkpointStateBlock(
                        kind = StateBlockKind.OFFLINE,
                        message = stringResource(R.string.experiences_offline_empty),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("experiences_empty_state"),
                    )
                }

                filteredItems.isEmpty() -> {
                    val emptyMessage = when {
                        search.isNotBlank() -> stringResource(R.string.experiences_empty_filtered)
                        activeFilter == ExperienceListFilter.ALLOWED -> stringResource(R.string.experiences_empty_allowed)
                        else -> stringResource(R.string.experiences_empty_blocked)
                    }
                    val actionLabel = when {
                        search.isNotBlank() -> stringResource(R.string.experiences_clear_search)

                        activeFilter == ExperienceListFilter.ALLOWED && blockedItems.isNotEmpty() ->
                            stringResource(R.string.experiences_view_blocked)

                        activeFilter == ExperienceListFilter.BLOCKED && allowedItems.isNotEmpty() ->
                            stringResource(R.string.experiences_view_allowed)

                        else -> null
                    }
                    val onAction: (() -> Unit)? = when {
                        search.isNotBlank() -> {
                            { search = "" }
                        }

                        activeFilter == ExperienceListFilter.ALLOWED && blockedItems.isNotEmpty() -> {
                            { activeFilter = ExperienceListFilter.BLOCKED }
                        }

                        activeFilter == ExperienceListFilter.BLOCKED && allowedItems.isNotEmpty() -> {
                            { activeFilter = ExperienceListFilter.ALLOWED }
                        }

                        else -> null
                    }
                    LinkpointStateBlock(
                        kind = StateBlockKind.EMPTY,
                        message = emptyMessage,
                        icon = Icons.Filled.Security,
                        actionLabel = actionLabel,
                        onAction = onAction,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("experiences_empty_state"),
                    )
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("experiences_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            items = filteredItems,
                            key = { it.experienceId.toString() },
                        ) { item ->
                            ExperienceRowCard(
                                item = item,
                                actionsEnabled = isConnected && expState.canManage && pendingExperienceId == null,
                                onInspect = { selectedExperienceId = item.experienceId },
                                onForget = { submitAction(item.experienceId, AgentExperienceAction.FORGET) },
                                onBlock = { submitAction(item.experienceId, AgentExperienceAction.BLOCK) },
                                onAllow = { submitAction(item.experienceId, AgentExperienceAction.ALLOW) },
                            )
                        }
                    }
                }
            }
        }
    }

    val detailId = selectedExperienceId
    if (detailId != null) {
        val detailItem = remember(detailId, expState.allowedIds, expState.blockedIds, expState.summaries) {
            ExperienceDisplayItem(
                experienceId = detailId,
                summary = expState.summaries[detailId],
                isAllowed = detailId in expState.allowedIds,
            )
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ThemedBottomSheet(
            onDismissRequest = { selectedExperienceId = null },
            paneTitleText = stringResource(R.string.experiences_detail_title),
            sheetState = sheetState,
            delegateHeaderFocus = true,
        ) {
            ExperienceDetailSheetContent(
                item = detailItem,
                actionsEnabled = isConnected && expState.canManage && pendingExperienceId == null,
                onClose = { selectedExperienceId = null },
                onForget = { submitAction(detailItem.experienceId, AgentExperienceAction.FORGET) },
                onBlock = { submitAction(detailItem.experienceId, AgentExperienceAction.BLOCK) },
                onAllow = { submitAction(detailItem.experienceId, AgentExperienceAction.ALLOW) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExperienceRowCard(
    item: ExperienceDisplayItem,
    actionsEnabled: Boolean,
    onInspect: () -> Unit,
    onForget: () -> Unit,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val idStr = item.experienceId.toString()
    val inspectCd = stringResource(R.string.experiences_detail_open_row_cd, item.displayTitle)
    val forgetCd = stringResource(R.string.experiences_forget_cd, item.displayTitle)
    val blockCd = stringResource(R.string.experiences_block_cd, item.displayTitle)
    val allowCd = stringResource(R.string.experiences_allow_cd, item.displayTitle)

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("experience_row_$idStr"),
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .audioClickable(role = Role.Button, onClick = onInspect)
                    .semantics { contentDescription = inspectCd }
                    .padding(vertical = 2.dp)
                    .testTag("experience_inspect_$idStr"),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = item.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.experiences_owner_label, item.displayOwner),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.displayDescription.isNotBlank()) {
                    Text(
                        text = item.displayDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onForget,
                    enabled = actionsEnabled,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = forgetCd }
                        .testTag("experience_forget_$idStr"),
                ) {
                    Text(stringResource(R.string.experiences_forget))
                }
                if (item.isAllowed) {
                    ThemedButton(
                        onClick = onBlock,
                        enabled = actionsEnabled,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { contentDescription = blockCd }
                            .testTag("experience_block_$idStr"),
                    ) {
                        Text(
                            text = stringResource(R.string.experiences_block),
                            color = cs.error,
                        )
                    }
                } else {
                    ThemedButton(
                        onClick = onAllow,
                        enabled = actionsEnabled,
                        variant = ThemedButtonVariant.PRIMARY,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { contentDescription = allowCd }
                            .testTag("experience_allow_$idStr"),
                    ) {
                        Text(stringResource(R.string.experiences_allow))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExperienceDetailSheetContent(
    item: ExperienceDisplayItem,
    actionsEnabled: Boolean,
    onClose: () -> Unit,
    onForget: () -> Unit,
    onBlock: () -> Unit,
    onAllow: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val closeCd = stringResource(R.string.experiences_detail_close_cd)
    val forgetCd = stringResource(R.string.experiences_forget_cd, item.displayTitle)
    val blockCd = stringResource(R.string.experiences_block_cd, item.displayTitle)
    val allowCd = stringResource(R.string.experiences_allow_cd, item.displayTitle)
    val maturityText = when (item.summary?.maturity) {
        13 -> stringResource(R.string.experiences_maturity_general)
        21 -> stringResource(R.string.experiences_maturity_moderate)
        42 -> stringResource(R.string.experiences_maturity_adult)
        else -> "—"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("experience_detail_sheet"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Security,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(22.dp),
            )
            val headerFocusRequester = LocalPanelHeaderFocusRequester.current
            Text(
                text = stringResource(R.string.experiences_detail_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (headerFocusRequester != null) {
                            Modifier.linkpointFocusableHeader(headerFocusRequester)
                        } else {
                            Modifier.linkpointHeading()
                        },
                    ),
            )
            ThemedIconButton(
                onClick = onClose,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = closeCd }
                    .testTag("experience_detail_close"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                )
            }
        }

        Text(
            text = item.displayTitle,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("experience_detail_name"),
        )
        Text(
            text = stringResource(
                if (item.isAllowed) {
                    R.string.experiences_detail_status_allowed
                } else {
                    R.string.experiences_detail_status_blocked
                },
            ),
            style = MaterialTheme.typography.labelLarge,
            color = if (item.isAllowed) cs.primary else cs.error,
        )
        Text(
            text = stringResource(R.string.experiences_owner_label, item.displayOwner),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("experience_detail_owner"),
        )
        Text(
            text = item.displayDescription.ifBlank {
                stringResource(R.string.experiences_detail_description_empty)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurface,
            modifier = Modifier.testTag("experience_detail_description"),
        )
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
        Text(
            text = stringResource(R.string.experiences_detail_maturity_label, maturityText),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("experience_detail_maturity"),
        )
        Text(
            text = stringResource(R.string.experiences_detail_slurl_label, item.displaySlurl),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("experience_detail_slurl"),
        )
        Text(
            text = stringResource(R.string.experiences_detail_uuid_label, item.experienceId.toString()),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.testTag("experience_detail_uuid"),
        )

        Spacer(Modifier.size(4.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedButton(
                onClick = onForget,
                enabled = actionsEnabled,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = forgetCd }
                    .testTag("experience_detail_forget"),
            ) {
                Text(stringResource(R.string.experiences_forget))
            }
            if (item.isAllowed) {
                ThemedButton(
                    onClick = onBlock,
                    enabled = actionsEnabled,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = blockCd }
                        .testTag("experience_detail_block"),
                ) {
                    Text(
                        text = stringResource(R.string.experiences_block),
                        color = cs.error,
                    )
                }
            } else {
                ThemedButton(
                    onClick = onAllow,
                    enabled = actionsEnabled,
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = allowCd }
                        .testTag("experience_detail_allow"),
                ) {
                    Text(stringResource(R.string.experiences_allow))
                }
            }
        }
    }
}
