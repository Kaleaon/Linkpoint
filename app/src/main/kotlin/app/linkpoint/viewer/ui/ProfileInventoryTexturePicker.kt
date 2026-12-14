package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.linkpoint.core.model.AvatarGroupEntry
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.DisplayNameValidationResult
import app.linkpoint.core.model.DisplayNameValidator
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.SetDisplayNameResult
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

private val cooldownDateFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/** Portrait slot being edited in [ProfileExtrasDialog]. */
internal enum class ProfilePortraitSlot {
    SECOND_LIFE,
    FIRST_LIFE,
}

private data class PickerTextureEntry(
    val item: InventoryItem,
    val assetId: UUID,
    val folderName: String,
)

/**
 * Modal Inventory Texture Picker for choosing a Second Life portrait or First Life photo
 * from the resident's inventory without typing raw asset UUIDs.
 */
@Composable
internal fun InventoryTexturePickerDialog(
    host: ViewerHost,
    slot: ProfilePortraitSlot,
    onSelectTexture: (UUID?) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val inventory by host.session.inventory.collectAsState()
    var query by remember { mutableStateOf("") }
    var loadingFolder by remember { mutableStateOf(false) }

    val texturesFolder = remember(inventory.folders) {
        inventory.folders.values.firstOrNull { it.typeDefault == 0 }
    }

    LaunchedEffect(texturesFolder?.id, inventory.loaded) {
        val folder = texturesFolder ?: return@LaunchedEffect
        if (folder.id !in inventory.loaded) {
            loadingFolder = true
            val _ = runCatching { host.session.fetchInventoryFolder(folder.id) }
            loadingFolder = false
        }
    }

    val allTextures = remember(inventory.items, inventory.folders) {
        buildList {
            for ((folderId, items) in inventory.items) {
                val folderName = inventory.folders[folderId]?.name.orEmpty()
                for (item in items) {
                    val assetId = item.assetId?.takeUnless { it == Messages.NULL_UUID } ?: continue
                    if (item.assetType == 0) {
                        add(PickerTextureEntry(item = item, assetId = assetId, folderName = folderName))
                    }
                }
            }
        }.sortedBy { it.item.name.lowercase() }
    }

    val filteredTextures = remember(allTextures, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            allTextures
        } else {
            allTextures.filter { entry ->
                entry.item.name.lowercase().contains(q) ||
                    entry.folderName.lowercase().contains(q)
            }
        }
    }

    val title = stringResource(
        if (slot == ProfilePortraitSlot.SECOND_LIFE) {
            R.string.social_texture_picker_title_sl
        } else {
            R.string.social_texture_picker_title_fl
        },
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            ThemedToolPanel(
                title = title,
                accentColor = cs.primary,
                onClose = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .heightIn(max = 600.dp)
                    .testTag("profile_texture_picker_dialog"),
            ) {
                ThemedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.social_texture_picker_search_label)) },
                    placeholder = { Text(stringResource(R.string.social_texture_picker_search_placeholder)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            ) {
                                Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.social_presence_and_logs_clear))
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("profile_texture_picker_search"),
                )

                when {
                    loadingFolder && filteredTextures.isEmpty() -> {
                        LinkpointLoadingState(
                            modifier = Modifier.fillMaxWidth(),
                            layout = LinkpointLoadingLayout.Block,
                            label = stringResource(R.string.social_texture_picker_loading),
                        )
                    }

                    filteredTextures.isEmpty() -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.social_texture_picker_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                            )
                            if (texturesFolder != null) {
                                ThemedButton(
                                    onClick = {
                                        scope.launch {
                                            loadingFolder = true
                                            val _ = runCatching { host.session.fetchInventoryFolder(texturesFolder.id) }
                                            loadingFolder = false
                                        }
                                    },
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("profile_texture_picker_load_btn"),
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.social_texture_picker_load_more))
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 340.dp)
                                .testTag("profile_texture_picker_list"),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(filteredTextures, key = { it.item.id }) { entry ->
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.surfaceContainerLow,
                                    border = BorderStroke(1.dp, cs.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 56.dp)
                                        .clickable(role = Role.Button) {
                                            onSelectTexture(entry.assetId)
                                        }
                                        .testTag("profile_texture_picker_item_${entry.item.id}"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ProfileTexturePreview(
                                            host = host,
                                            textureId = entry.assetId,
                                            contentDescription = entry.item.name,
                                            isAvatarPortrait = false,
                                            modifier = Modifier.size(44.dp),
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = entry.item.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (entry.folderName.isNotBlank()) {
                                                Text(
                                                    text = entry.folderName,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cs.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedButton(
                        onClick = { onSelectTexture(null) },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("profile_texture_picker_clear_btn"),
                    ) {
                        Text(stringResource(R.string.social_profile_portrait_clear))
                    }
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.social_info_cancel))
                    }
                }
            }
        }
    }
}

/**
 * Modal dialog for updating the resident's own Second Life display name via `SetDisplayName`.
 */
@Composable
internal fun EditDisplayNameDialog(
    host: ViewerHost,
    currentAvatarName: AvatarName?,
    onUpdated: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var input by remember(currentAvatarName?.displayName) {
        mutableStateOf(currentAvatarName?.displayName.orEmpty())
    }
    var submitting by remember { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }

    val validation = remember(input) { DisplayNameValidator.validate(input) }
    val codePoints = remember(input) {
        val trimmed = input.trim()
        trimmed.codePointCount(0, trimmed.length)
    }
    val validationError = when (val v = validation) {
        is DisplayNameValidationResult.Valid -> null

        is DisplayNameValidationResult.Invalid -> when (v.reason) {
            DisplayNameValidationResult.Reason.EMPTY -> stringResource(R.string.social_profile_display_name_empty_error)
            DisplayNameValidationResult.Reason.TOO_LONG -> stringResource(R.string.social_profile_display_name_too_long_error)
            DisplayNameValidationResult.Reason.INVALID_CHARACTERS -> stringResource(R.string.social_profile_display_name_invalid_chars_error)
        }
    }

    val nextUpdateLabel = remember(currentAvatarName?.nextUpdateMs) {
        val ts = currentAvatarName?.nextUpdateMs ?: return@remember null
        if (ts > System.currentTimeMillis()) {
            Instant.ofEpochMilli(ts)
                .atZone(ZoneId.systemDefault())
                .format(cooldownDateFmt.withLocale(Locale.getDefault()))
        } else {
            null
        }
    }

    val unavailableMsg = stringResource(R.string.social_profile_display_name_unavailable)
    val cooldownHint = stringResource(R.string.social_profile_display_name_cooldown_hint)

    Dialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            ThemedToolPanel(
                title = stringResource(R.string.social_profile_display_name_dialog_title),
                accentColor = cs.primary,
                onClose = { if (!submitting) onDismiss() },
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .testTag("profile_edit_display_name_dialog"),
            ) {
                ThemedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        serverError = null
                    },
                    label = { Text(stringResource(R.string.social_profile_display_name_input_label, codePoints)) },
                    isError = validationError != null || serverError != null,
                    errorMessage = serverError ?: validationError,
                    supportingText = {
                        val msg = serverError ?: validationError ?: cooldownHint
                        Text(text = msg)
                    },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("profile_display_name_input"),
                )

                if (nextUpdateLabel != null) {
                    Text(
                        text = stringResource(R.string.social_profile_display_name_cooldown_until, nextUpdateLabel),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.tertiary,
                        modifier = Modifier.linkpointPoliteStatus(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        enabled = !submitting,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.social_info_cancel))
                    }
                    ThemedButton(
                        onClick = {
                            scope.launch {
                                submitting = true
                                serverError = null
                                when (val result = host.session.setDisplayName(input)) {
                                    is SetDisplayNameResult.Accepted -> {
                                        onUpdated(result.avatarName.displayName)
                                    }

                                    is SetDisplayNameResult.Cooldown -> {
                                        serverError = result.reason.ifBlank { cooldownHint }
                                    }

                                    is SetDisplayNameResult.Rejected -> {
                                        serverError = result.reason
                                    }

                                    SetDisplayNameResult.CapabilityUnavailable -> {
                                        serverError = unavailableMsg
                                    }
                                }
                                submitting = false
                            }
                        },
                        enabled = !submitting && validation is DisplayNameValidationResult.Valid,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("profile_display_name_save_btn"),
                    ) {
                        Text(
                            stringResource(
                                if (submitting) {
                                    R.string.social_profile_display_name_saving
                                } else {
                                    R.string.social_profile_display_name_save
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Modal inspector showing full group profile details loaded via `requestGroupProfileAsync`.
 */
@Composable
internal fun ProfileGroupInspectorDialog(
    host: ViewerHost,
    group: AvatarGroupEntry,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var loading by remember(group.groupId) { mutableStateOf(true) }
    var detail by remember(group.groupId) { mutableStateOf<GroupProfile?>(null) }

    LaunchedEffect(group.groupId) {
        loading = true
        detail = runCatching { host.session.requestGroupProfileAsync(group.groupId) }.getOrNull()
        loading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            ThemedToolPanel(
                title = detail?.name?.ifBlank { group.groupName } ?: group.groupName,
                accentColor = cs.primary,
                onClose = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .heightIn(max = 520.dp)
                    .testTag("profile_group_inspector_dialog"),
            ) {
                when {
                    loading -> LinkpointLoadingState(
                        modifier = Modifier.fillMaxWidth(),
                        layout = LinkpointLoadingLayout.Block,
                        label = stringResource(R.string.social_profile_group_loading),
                    )

                    detail == null -> Text(
                        text = stringResource(R.string.social_profile_group_unavailable, group.groupName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )

                    else -> {
                        val gp = detail!!
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ProfileTexturePreview(
                                host = host,
                                textureId = gp.insigniaId.takeUnless { it == Messages.NULL_UUID } ?: group.insigniaId,
                                contentDescription = gp.name,
                                isAvatarPortrait = false,
                                modifier = Modifier.size(60.dp),
                            )
                            val enrollment = stringResource(
                                if (gp.openEnrollment) {
                                    R.string.social_profile_group_open_enrollment
                                } else {
                                    R.string.social_profile_group_invite_only
                                },
                            )
                            val feeLabel = if (gp.membershipFee <= 0) {
                                stringResource(R.string.social_profile_group_free)
                            } else {
                                stringResource(R.string.social_profile_group_fee, gp.membershipFee)
                            }
                            val membersLabel = pluralStringResource(
                                R.plurals.social_profile_group_members,
                                gp.memberCount,
                                gp.memberCount,
                            )
                            val rolesLabel = pluralStringResource(
                                R.plurals.social_profile_group_roles,
                                gp.roleCount,
                                gp.roleCount,
                            )
                            Text(
                                text = stringResource(
                                    R.string.social_profile_group_stats,
                                    membersLabel,
                                    rolesLabel,
                                    enrollment,
                                    feeLabel,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                text = gp.charter.ifBlank { stringResource(R.string.social_profile_group_charter_empty) },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    ThemedButton(
                        onClick = onDismiss,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.social_info_close))
                    }
                }
            }
        }
    }
}
