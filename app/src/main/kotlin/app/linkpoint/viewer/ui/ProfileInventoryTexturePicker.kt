package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AvatarGroupEntry
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.DisplayNameValidationResult
import app.linkpoint.core.model.DisplayNameValidator
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.SetDisplayNameResult
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.AsyncLoadState
import app.linkpoint.viewer.ui.components.LinkpointAsyncStateContainer
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.loadAsyncOrError
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private val cooldownDateFmt: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/** Portrait slot being edited in [ProfileExtrasDialog]. */
internal enum class ProfilePortraitSlot {
    SECOND_LIFE,
    FIRST_LIFE,
}

internal data class PickerTextureEntry(
    val item: InventoryItem,
    val displayName: String,
    val assetId: UUID,
    val folderName: String,
)

/**
 * Selects the root folder to fetch for the profile texture picker:
 * - For My Inventory (`useLibrary == false`), selects the personal Textures folder
 *   (`typeDefault == 0 && !isLibraryFolder(id)`).
 * - For Library (`useLibrary == true`), selects a Library Textures folder if present,
 *   otherwise [InventoryState.libraryRootId] (or null when the grid has no Library).
 */
internal fun selectProfileTexturesRootFolderId(
    inventory: InventoryState,
    useLibrary: Boolean = false,
): UUID? {
    if (useLibrary) {
        val libraryRootId = inventory.libraryRootId ?: return null
        return inventory.folders.values.firstOrNull {
            it.typeDefault == InventoryActionLogic.ASSET_TEXTURE && inventory.isLibraryFolder(it.id)
        }?.id ?: libraryRootId
    }
    return inventory.personalSystemFolderId(InventoryActionLogic.ASSET_TEXTURE)
}

/**
 * Returns the unloaded non-Trash folder IDs inside the active profile textures root subtree
 * (My Inventory Textures or Library), ready to pass to [app.linkpoint.core.ViewerSession.fetchInventoryFolders].
 */
internal fun collectUnloadedProfileTextureFolderIds(
    inventory: InventoryState,
    useLibrary: Boolean = false,
): List<UUID> {
    val rootFolderId = selectProfileTexturesRootFolderId(inventory, useLibrary) ?: return emptyList()
    val trashId = inventory.trashFolderId()
    return inventory.subtreeFolderIds(rootFolderId).filter { folderId ->
        folderId !in inventory.loaded &&
            folderId != trashId &&
            !inventory.isFolderInTrash(folderId)
    }
}

/**
 * Pure, JVM-testable texture collector for [InventoryTexturePickerDialog]:
 * - Scopes results to My Inventory (`useLibrary == false`) or Library (`useLibrary == true`, when present).
 * - Excludes Trash folders, trashed items, and `AT_LINK` items pointing into Trash.
 * - Resolves `AT_LINK` targets through [InventoryState.resolveItem] and
 *   [BuildStudioTextureLogic.resolvePickerAssetId] (dropping unresolved or NIL targets).
 * - Searches and sorts by resolved target name (falling back to link name), description, or folder name.
 */
internal fun collectProfilePickerTextures(
    inventory: InventoryState,
    query: String = "",
    useLibrary: Boolean = false,
    locale: Locale = Locale.getDefault(),
): List<PickerTextureEntry> {
    val effectiveUseLibrary = useLibrary && inventory.libraryRootId != null
    val trashId = inventory.trashFolderId()
    val needle = query.trim().lowercase()
    return buildList {
        for ((folderId, items) in inventory.items) {
            if (folderId == trashId || inventory.isFolderInTrash(folderId)) continue
            if (inventory.isLibraryFolder(folderId) != effectiveUseLibrary) continue
            val folderName = inventory.folders[folderId]?.name.orEmpty()
            for (item in items) {
                if (inventory.isLibraryItem(item) != effectiveUseLibrary) continue
                if (inventory.isItemInTrash(item)) continue
                val resolved = inventory.resolveItem(item)
                if (inventory.isItemInTrash(resolved)) continue
                if (inventory.effectiveAssetTypeForResolved(resolved) != InventoryActionLogic.ASSET_TEXTURE) continue
                val assetId = BuildStudioTextureLogic.resolvePickerAssetId(inventory, item) ?: continue
                val displayName = BuildStudioTextureLogic.resolvePickerDisplayName(inventory, item)
                if (needle.isNotEmpty()) {
                    val displayDescription = resolved.description.ifBlank { item.description }
                    val matches = displayName.lowercase().contains(needle) ||
                        folderName.lowercase().contains(needle) ||
                        displayDescription.lowercase().contains(needle)
                    if (!matches) continue
                }
                add(
                    PickerTextureEntry(
                        item = item,
                        displayName = displayName,
                        assetId = assetId,
                        folderName = folderName,
                    ),
                )
            }
        }
    }.sortedWith(
        compareBy<PickerTextureEntry, String>(LocaleFormatters.stringComparator(locale = locale)) { it.displayName }
            .thenBy { it.item.id },
    )
}

/** Runs [collectProfilePickerTextures] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
internal suspend fun collectProfilePickerTexturesOffMainThread(
    inventory: InventoryState,
    query: String = "",
    useLibrary: Boolean = false,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    locale: Locale = Locale.getDefault(),
): List<PickerTextureEntry> = withContext(dispatcher) {
    collectProfilePickerTextures(
        inventory = inventory,
        query = query,
        useLibrary = useLibrary,
        locale = locale,
    )
}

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
    titleOverride: String? = null,
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val inventory by host.session.inventory.collectAsState()
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    var query by remember { mutableStateOf("") }
    var useLibrary by remember { mutableStateOf(false) }
    val effectiveUseLibrary = useLibrary && inventory.libraryRootId != null
    var loadingFolder by remember { mutableStateOf(false) }
    var attemptedFolderIds by remember(effectiveUseLibrary) { mutableStateOf(emptySet<UUID>()) }

    val texturesRootFolderId = remember(inventory.folders, inventory.libraryRootId, effectiveUseLibrary) {
        selectProfileTexturesRootFolderId(inventory, useLibrary = effectiveUseLibrary)
    }

    LaunchedEffect(texturesRootFolderId, effectiveUseLibrary, inventory.folders, inventory.loaded) {
        val unloaded = collectUnloadedProfileTextureFolderIds(inventory, useLibrary = effectiveUseLibrary)
            .filterNot { it in attemptedFolderIds }
        if (unloaded.isNotEmpty()) {
            attemptedFolderIds = attemptedFolderIds + unloaded
            loadingFolder = true
            try {
                host.session.fetchInventoryFolders(unloaded)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort folder load; empty state remains actionable.
            } finally {
                loadingFolder = false
            }
        }
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    var filteredTextures by remember { mutableStateOf<List<PickerTextureEntry>>(emptyList()) }
    var hasLoadedTextures by remember { mutableStateOf(false) }
    var lastAsyncQuery by remember { mutableStateOf(query) }
    val filterGeneration = remember { AtomicInteger(0) }
    LaunchedEffect(inventory, query, effectiveUseLibrary, activeLocaleTags, defaultLocale, filterDispatcher) {
        // Claim the generation up front so an older in-flight filter can
        // never publish after this effect has started.
        val generation = filterGeneration.incrementAndGet()
        val queryChanged = query != lastAsyncQuery
        lastAsyncQuery = query
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = queryChanged,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedTextures,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        // Run the filter to completion even if this effect is restarted by
        // a fresh inventory emission while it is in flight: cancelling and
        // re-queueing on every emission can starve the first result
        // indefinitely under a busy inventory crawl (the same starvation
        // WardrobeLayerPickerSheet already guards against). The generation
        // guard keeps a superseded result from overwriting a newer one.
        val filtered = withContext(NonCancellable) {
            collectProfilePickerTexturesOffMainThread(
                inventory = inventory,
                query = query,
                useLibrary = effectiveUseLibrary,
                dispatcher = filterDispatcher,
                locale = defaultLocale,
            )
        }
        if (filterGeneration.get() == generation) {
            filteredTextures = filtered
            hasLoadedTextures = true
        }
    }

    val title = titleOverride ?: stringResource(
        if (slot == ProfilePortraitSlot.SECOND_LIFE) {
            R.string.social_texture_picker_title_sl
        } else {
            R.string.social_texture_picker_title_fl
        },
    )

    ThemedDialog(
        title = title,
        onDismissRequest = onDismiss,
        accentColor = cs.primary,
        maxWidth = 520.dp,
        maxHeight = 600.dp,
        scrollableBody = false,
        modifier = Modifier.testTag("profile_texture_picker_dialog"),
    ) {
        ThemedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(stringResource(R.string.social_texture_picker_search_label)) },
            placeholder = { Text(stringResource(R.string.social_texture_picker_search_placeholder)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    ThemedIconButton(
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

        if (inventory.libraryRootId != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile_texture_picker_scope_switcher"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThemedChip(
                    selected = !effectiveUseLibrary,
                    onClick = { useLibrary = false },
                    label = { Text(stringResource(R.string.inventory_picker_root_my_inventory)) },
                    modifier = Modifier.testTag("profile_texture_picker_scope_personal"),
                )
                ThemedChip(
                    selected = effectiveUseLibrary,
                    onClick = { useLibrary = true },
                    label = { Text(stringResource(R.string.inventory_tab_library)) },
                    modifier = Modifier.testTag("profile_texture_picker_scope_library"),
                )
            }
        }

        when {
            (loadingFolder || !hasLoadedTextures) && filteredTextures.isEmpty() -> {
                LinkpointLoadingState(
                    modifier = Modifier.fillMaxWidth(),
                    layout = LinkpointLoadingLayout.Block,
                    label = stringResource(R.string.social_texture_picker_loading),
                    // Bounded: this loader sits beside the interactive search field while
                    // filtering runs on a background dispatcher; an unbounded crystal loop
                    // recomposes every frame indefinitely (and never lets Compose idle)
                    // until the result lands.
                    boundedAnimation = true,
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
                    if (texturesRootFolderId != null) {
                        ThemedButton(
                            onClick = {
                                scope.launch {
                                    loadingFolder = true
                                    try {
                                        val unloaded = collectUnloadedProfileTextureFolderIds(
                                            inventory,
                                            useLibrary = effectiveUseLibrary,
                                        )
                                        if (unloaded.isNotEmpty()) {
                                            attemptedFolderIds = attemptedFolderIds + unloaded
                                            host.session.fetchInventoryFolders(unloaded)
                                        } else {
                                            host.session.fetchInventoryFolder(texturesRootFolderId, force = true)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        // Best-effort folder load; empty state remains actionable.
                                    } finally {
                                        loadingFolder = false
                                    }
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
                                .audioClickable(role = Role.Button) {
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
                                    contentDescription = entry.displayName,
                                    isAvatarPortrait = false,
                                    previewSize = 44.dp,
                                    modifier = Modifier.size(44.dp),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = entry.displayName,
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

    ThemedDialog(
        title = stringResource(R.string.social_profile_display_name_dialog_title),
        onDismissRequest = onDismiss,
        canDismiss = !submitting,
        accentColor = cs.primary,
        maxWidth = 460.dp,
        modifier = Modifier.testTag("profile_edit_display_name_dialog"),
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

/**
 * Modal inspector showing full group profile details loaded via `requestGroupProfileAsync`.
 */
@Composable
internal fun ProfileGroupInspectorDialog(
    host: ViewerHost,
    group: AvatarGroupEntry,
    onDismiss: () -> Unit,
    loadGroupProfile: suspend (UUID) -> GroupProfile? = { groupId ->
        host.session.requestGroupProfileAsync(groupId)
    },
) {
    val cs = MaterialTheme.colorScheme
    val loadingLabel = stringResource(R.string.social_profile_group_loading)
    val unavailableMsg = stringResource(R.string.social_profile_group_unavailable, group.groupName)
    var groupState by remember(group.groupId) {
        mutableStateOf<AsyncLoadState<GroupProfile>>(AsyncLoadState.Loading(loadingLabel))
    }
    var groupLoadAttempt by remember(group.groupId) { mutableIntStateOf(0) }

    LaunchedEffect(group.groupId, groupLoadAttempt) {
        groupState = AsyncLoadState.Loading(loadingLabel)
        groupState = loadAsyncOrError(
            errorMessage = unavailableMsg,
            fetch = { loadGroupProfile(group.groupId) },
        )
    }

    val loadedGroup = (groupState as? AsyncLoadState.Loaded)?.data

    ThemedDialog(
        title = loadedGroup?.name?.ifBlank { group.groupName } ?: group.groupName,
        onDismissRequest = onDismiss,
        accentColor = cs.primary,
        maxWidth = 480.dp,
        maxHeight = 520.dp,
        scrollableBody = false,
        modifier = Modifier.testTag("profile_group_inspector_dialog"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
        ) {
            LinkpointAsyncStateContainer(
                state = groupState,
                modifier = Modifier.fillMaxWidth(),
                loadingLabel = loadingLabel,
                loadingLayout = LinkpointLoadingLayout.Block,
                errorMessage = unavailableMsg,
                onRetry = { groupLoadAttempt++ },
                testTagPrefix = "profile_group_inspector",
            ) { gp ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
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
                            previewSize = 60.dp,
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
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            ThemedButton(
                onClick = onDismiss,
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("profile_group_inspector_close_btn"),
            ) {
                Text(stringResource(R.string.social_info_close))
            }
        }
    }
}
