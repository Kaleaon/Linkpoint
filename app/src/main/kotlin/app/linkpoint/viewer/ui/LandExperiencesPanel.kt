package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ExperienceSummary
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LinkpointStateBlock
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointFieldError
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** List categories supported by [LandExperiencesPanel]. */
enum class LandExperienceListKind(val tagSuffix: String) {
    KEY("key"),
    ALLOWED("allowed"),
    BLOCKED("blocked"),
}

/**
 * Shared Experiences management panel used by both About Land (`Allowed`, `Blocked`) and
 * Estate Admin (`Key`, `Allowed`, `Blocked`).
 *
 * Supports filter chips with live counts, Experience search via `FindExperienceByName` or direct
 * UUID entry, single-tap removal, read-only permission gating, and an unsupported-grid state for
 * OpenSim / LocalGrid sessions.
 */
@Composable
fun LandExperiencesPanel(
    scopeTag: String,
    categories: List<LandExperienceListKind>,
    listsByCategory: Map<LandExperienceListKind, List<UUID>>,
    summaries: Map<UUID, ExperienceSummary>,
    isConnected: Boolean,
    capabilitiesAvailable: Boolean,
    findByNameAvailable: Boolean,
    canEdit: Boolean,
    loading: Boolean,
    error: String?,
    helperTextFor: @Composable (LandExperienceListKind) -> String,
    onAddExperience: suspend (LandExperienceListKind, UUID) -> Result<Unit>,
    onRemoveExperience: suspend (LandExperienceListKind, UUID) -> Result<Unit>,
    onRefresh: () -> Unit,
    onSearchByName: suspend (String) -> Result<List<ExperienceSummary>>,
    modifier: Modifier = Modifier,
    showReadOnlyNotice: Boolean = false,
    worldInput: WorldInputController? = null,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val coroutineScope = rememberCoroutineScope()
    var activeCategoryName by rememberSaveable(scopeTag) {
        mutableStateOf((categories.firstOrNull() ?: LandExperienceListKind.ALLOWED).name)
    }
    val activeCategory = categories.firstOrNull { it.name == activeCategoryName }
        ?: categories.firstOrNull()
        ?: LandExperienceListKind.ALLOWED

    var showAddDialog by remember { mutableStateOf(false) }
    var actionBusy by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${scopeTag}_experiences_panel"),
        verticalArrangement = Arrangement.spacedBy(density.sectionSpacing),
    ) {
        if (!isConnected) {
            SimulatorReconnectingBanner(
                testTag = "${scopeTag}_experiences_reconnecting_banner",
            )
        }

        if (isConnected && !capabilitiesAvailable) {
            LinkpointStateBlock(
                kind = StateBlockKind.EMPTY,
                title = stringResource(R.string.settings_land_experiences_unsupported_title),
                message = stringResource(R.string.settings_land_experiences_unsupported_body),
                icon = Icons.Filled.Security,
                scrollable = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${scopeTag}_experiences_unsupported_state"),
            )
            return
        }

        if (showReadOnlyNotice && !canEdit) {
            ThemedSurface(
                containerColor = cs.surfaceContainerHigh,
                contentColor = cs.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${scopeTag}_experiences_read_only_banner"),
            ) {
                Text(
                    text = stringResource(R.string.settings_land_experiences_read_only_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing)) {
            ThemedFlowActionRow(
                horizontalSpacing = density.listSpacing,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            ) {
                for (category in categories) {
                    val count = listsByCategory[category].orEmpty().size
                    val label = when (category) {
                        LandExperienceListKind.KEY -> stringResource(R.string.settings_land_experiences_chip_key, count)
                        LandExperienceListKind.ALLOWED -> stringResource(R.string.settings_land_experiences_chip_allowed, count)
                        LandExperienceListKind.BLOCKED -> stringResource(R.string.settings_land_experiences_chip_blocked, count)
                    }
                    ThemedChip(
                        selected = activeCategory == category,
                        onClick = {
                            activeCategoryName = category.name
                            actionError = null
                        },
                        label = { Text(label) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("${scopeTag}_experiences_chip_${category.tagSuffix}"),
                    )
                }
            }

            Text(
                text = helperTextFor(activeCategory),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("${scopeTag}_experiences_helper_text"),
            )
        }

        ThemedButton(
            onClick = {
                actionError = null
                showAddDialog = true
            },
            enabled = isConnected && canEdit && !actionBusy,
            variant = ThemedButtonVariant.OUTLINED,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("${scopeTag}_experiences_add_btn"),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_land_experiences_add_button))
        }

        val visibleError = actionError ?: error
        if (!visibleError.isNullOrBlank()) {
            ThemedSurface(
                containerColor = cs.errorContainer,
                contentColor = cs.onErrorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .linkpointAssertiveAlert()
                    .testTag("${scopeTag}_experiences_error_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(density.cardPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                ) {
                    Text(
                        text = visibleError,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    if (isConnected) {
                        ThemedButton(
                            onClick = {
                                actionError = null
                                onRefresh()
                            },
                            variant = ThemedButtonVariant.TEXT,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("${scopeTag}_experiences_retry_btn"),
                        ) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                }
            }
        }

        val activeIds = listsByCategory[activeCategory].orEmpty()
        if (loading && activeIds.isEmpty()) {
            LinkpointLoadingState(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${scopeTag}_experiences_loading"),
                layout = LinkpointLoadingLayout.Inline,
                label = stringResource(R.string.settings_land_experiences_loading),
                boundedAnimation = true,
            )
        } else if (activeIds.isEmpty()) {
            val emptyText = when (activeCategory) {
                LandExperienceListKind.KEY -> stringResource(R.string.settings_land_experiences_empty_key)
                LandExperienceListKind.ALLOWED -> stringResource(R.string.settings_land_experiences_empty_allowed)
                LandExperienceListKind.BLOCKED -> stringResource(R.string.settings_land_experiences_empty_blocked)
            }
            ThemedSurface(
                containerColor = cs.surfaceContainer,
                contentColor = cs.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${scopeTag}_experiences_empty"),
            ) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${scopeTag}_experiences_list"),
                verticalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                for (expId in activeIds) {
                    val summary = summaries[expId]
                    val title = summary?.name?.takeIf { it.isNotBlank() } ?: expId.toString()
                    val ownerName = summary?.ownerName?.takeIf { it.isNotBlank() } ?: "—"
                    val maturityLabel = summary?.maturityLabel?.takeIf { it != "—" }
                    val subtitle = if (maturityLabel != null) {
                        stringResource(R.string.settings_land_experiences_owner_with_maturity, ownerName, maturityLabel)
                    } else {
                        stringResource(R.string.settings_land_experiences_owner_only, ownerName)
                    }
                    val removeCd = stringResource(R.string.settings_land_experiences_remove_cd, title)
                    ThemedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 72.dp)
                            .testTag("${scopeTag}_experience_card_$expId"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(density.cardPadding),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            ThemedButton(
                                onClick = {
                                    if (!isConnected || !canEdit || actionBusy) return@ThemedButton
                                    actionBusy = true
                                    actionError = null
                                    val _ = coroutineScope.launch {
                                        try {
                                            val result = onRemoveExperience(activeCategory, expId)
                                            result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }?.let { msg ->
                                                actionError = msg
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } finally {
                                            actionBusy = false
                                        }
                                    }
                                },
                                enabled = isConnected && canEdit && !actionBusy,
                                variant = ThemedButtonVariant.TEXT,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = cs.error,
                                    disabledContentColor = cs.onSurfaceVariant.copy(alpha = 0.38f),
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { contentDescription = removeCd }
                                    .testTag("${scopeTag}_experience_remove_$expId"),
                            ) {
                                Text(stringResource(R.string.settings_land_experiences_remove))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddLandExperienceDialog(
            scopeTag = scopeTag,
            existingIds = listsByCategory[activeCategory].orEmpty().toSet(),
            findByNameAvailable = findByNameAvailable,
            actionBusy = actionBusy,
            worldInput = worldInput,
            onSearchByName = onSearchByName,
            onSelectExperience = { expId ->
                if (!isConnected || !canEdit || actionBusy) return@AddLandExperienceDialog
                actionBusy = true
                actionError = null
                val _ = coroutineScope.launch {
                    try {
                        val result = onAddExperience(activeCategory, expId)
                        val err = result.exceptionOrNull()
                        if (err != null) {
                            actionError = err.message?.takeIf { it.isNotBlank() }
                        } else {
                            showAddDialog = false
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        actionBusy = false
                    }
                }
            },
            onDismiss = {
                if (!actionBusy) {
                    showAddDialog = false
                }
            },
        )
    }
}

@Composable
private fun AddLandExperienceDialog(
    scopeTag: String,
    existingIds: Set<UUID>,
    findByNameAvailable: Boolean,
    actionBusy: Boolean,
    worldInput: WorldInputController?,
    onSearchByName: suspend (String) -> Result<List<ExperienceSummary>>,
    onSelectExperience: (UUID) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<ExperienceSummary>>(emptyList()) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val alreadyInListMsg = stringResource(R.string.settings_land_experiences_already_in_list)
    val invalidUuidMsg = stringResource(R.string.settings_land_experiences_invalid_uuid)

    val parsedUuid = remember(query) { parseExperienceUuidInput(query) }

    LaunchedEffect(query, findByNameAvailable) {
        val trimmed = query.trim()
        validationError = null
        searchError = null
        if (!findByNameAvailable || trimmed.length < 2 || parsedUuid != null) {
            searching = false
            searchResults = emptyList()
            return@LaunchedEffect
        }
        delay(250)
        searching = true
        try {
            val result = onSearchByName(trimmed)
            result.fold(
                onSuccess = { items ->
                    searchResults = items
                    searchError = null
                },
                onFailure = { err ->
                    searchResults = emptyList()
                    searchError = err.message?.takeIf { it.isNotBlank() }
                },
            )
        } catch (e: CancellationException) {
            throw e
        } finally {
            searching = false
        }
    }

    val fieldModifier = if (worldInput != null) {
        Modifier
            .fillMaxWidth()
            .worldTextInputFocus(worldInput)
            .testTag("${scopeTag}_experiences_add_input")
    } else {
        Modifier
            .fillMaxWidth()
            .testTag("${scopeTag}_experiences_add_input")
    }

    ThemedDialog(
        title = stringResource(R.string.settings_land_experiences_add_dialog_title),
        subtitle = if (findByNameAvailable) {
            stringResource(R.string.settings_land_experiences_add_dialog_subtitle)
        } else {
            stringResource(R.string.settings_land_experiences_add_dialog_subtitle_uuid_only)
        },
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("${scopeTag}_experiences_add_dialog"),
        dismissButton = {
            ThemedButton(
                onClick = onDismiss,
                enabled = !actionBusy,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("${scopeTag}_experiences_add_cancel_btn"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
        confirmButton = {
            ThemedButton(
                onClick = {
                    val id = parsedUuid
                    when {
                        id == null -> validationError = invalidUuidMsg

                        id in existingIds -> validationError = alreadyInListMsg

                        else -> {
                            validationError = null
                            onSelectExperience(id)
                        }
                    }
                },
                enabled = !actionBusy && query.isNotBlank(),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("${scopeTag}_experiences_add_confirm_btn"),
            ) {
                Text(stringResource(R.string.settings_land_experiences_add_by_uuid))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            ThemedTextField(
                value = query,
                onValueChange = {
                    query = it
                    validationError = null
                },
                label = {
                    Text(
                        if (findByNameAvailable) {
                            stringResource(R.string.settings_land_experiences_search_label)
                        } else {
                            stringResource(R.string.settings_land_experiences_search_label_uuid_only)
                        },
                    )
                },
                singleLine = true,
                enabled = !actionBusy,
                isError = validationError != null,
                modifier = fieldModifier.linkpointFieldError(validationError),
            )

            val activeError = validationError ?: searchError
            if (!activeError.isNullOrBlank()) {
                Text(
                    text = activeError,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.error,
                    modifier = Modifier.testTag("${scopeTag}_experiences_add_error"),
                )
            }

            if (searching) {
                LinkpointLoadingState(
                    modifier = Modifier.fillMaxWidth(),
                    layout = LinkpointLoadingLayout.Inline,
                    label = stringResource(R.string.settings_land_experiences_searching),
                    boundedAnimation = true,
                )
            } else if (findByNameAvailable && query.trim().length >= 2 && parsedUuid == null) {
                if (searchResults.isEmpty() && searchError == null) {
                    Text(
                        text = stringResource(R.string.settings_land_experiences_search_empty, query.trim()),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
                    ) {
                        for (item in searchResults) {
                            val alreadyPresent = item.experienceId in existingIds
                            val title = item.name.ifBlank { item.experienceId.toString() }
                            val owner = item.ownerName.ifBlank { "—" }
                            val maturity = item.maturityLabel.takeIf { it != "—" }
                            val subtitle = if (maturity != null) {
                                stringResource(R.string.settings_land_experiences_owner_with_maturity, owner, maturity)
                            } else {
                                stringResource(R.string.settings_land_experiences_owner_only, owner)
                            }
                            ThemedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 56.dp)
                                    .testTag("${scopeTag}_experiences_search_result_${item.experienceId}"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    ThemedButton(
                                        onClick = {
                                            if (alreadyPresent) {
                                                validationError = alreadyInListMsg
                                            } else {
                                                onSelectExperience(item.experienceId)
                                            }
                                        },
                                        enabled = !actionBusy && !alreadyPresent,
                                        variant = ThemedButtonVariant.OUTLINED,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("${scopeTag}_experiences_search_add_${item.experienceId}"),
                                    ) {
                                        Text(stringResource(R.string.settings_land_experiences_add_item_action))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun parseExperienceUuidInput(raw: String): UUID? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return runCatching { UUID.fromString(trimmed) }.getOrNull()?.takeUnless { it == Messages.NULL_UUID }
}
