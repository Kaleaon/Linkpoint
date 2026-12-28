package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Filterable modal sheet allowing the resident to browse inventory wearables, BoM layers, and
 * mesh attachments and either stack them cleanly (`wearLayer`) or replace the active slot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WardrobeLayerPickerSheet(
    host: ViewerHost,
    initialSlot: WearableType?,
    initialCategory: LayerManagerCategory,
    wornWearableIds: Set<UUID>,
    attachedIds: Set<UUID>,
    onWearItem: (InventoryItem, Boolean) -> Unit,
    onDismiss: () -> Unit,
    wearEnabled: Boolean = true,
    filterDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val inv by host.session.inventory.collectAsState()
    val crawlProgress by host.session.inventoryCrawlProgress.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedSlot by remember(initialSlot) { mutableStateOf(initialSlot) }
    var selectedCategory by remember(initialSlot, initialCategory) {
        mutableStateOf(
            if (initialSlot != null) LayerManagerCategory.ALL else initialCategory,
        )
    }
    var searchQuery by remember { mutableStateOf("") }
    var fetchingFolders by remember { mutableStateOf(false) }
    var fetchMessage by remember { mutableStateOf<String?>(null) }

    val unloadedFolders = remember(inv) {
        BomLayerManagerLogic.unloadedWardrobeFolderIds(inv)
    }

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    var candidates by remember { mutableStateOf<List<InventoryWardrobeCandidate>>(emptyList()) }
    var hasLoadedCandidates by remember { mutableStateOf(false) }
    var lastAsyncQuery by remember { mutableStateOf(searchQuery) }
    val filterGeneration = remember { AtomicInteger(0) }
    LaunchedEffect(
        inv,
        wornWearableIds,
        attachedIds,
        selectedSlot,
        selectedCategory,
        searchQuery,
        activeLocaleTags,
        defaultLocale,
        filterDispatcher,
    ) {
        // Claim the generation up front so an older in-flight filter can
        // never publish after this effect has started.
        val generation = filterGeneration.incrementAndGet()
        val queryChanged = searchQuery != lastAsyncQuery
        lastAsyncQuery = searchQuery
        val debounceMs = InventoryActionLogic.queryCoalescingDelayMs(
            queryChanged = queryChanged,
            isCrawling = crawlProgress.isCrawling,
            hasPreviousResult = hasLoadedCandidates,
        )
        if (debounceMs > 0L) {
            delay(debounceMs)
        }
        // Run the filter to completion even if this effect is restarted by
        // a fresh inventory/worn-state emission while it is in flight:
        // cancelling and re-queueing on every emission can starve the
        // first result indefinitely under a busy inventory crawl. The
        // generation guard keeps a superseded result from overwriting a
        // newer one.
        val filtered = withContext(NonCancellable) {
            BomLayerManagerLogic.collectWardrobeCandidatesOffMainThread(
                inv = inv,
                wornWearableIds = wornWearableIds,
                attachedIds = attachedIds,
                filterSlot = selectedSlot,
                category = selectedCategory,
                query = searchQuery,
                dispatcher = filterDispatcher,
                locale = defaultLocale,
            )
        }
        if (filterGeneration.get() == generation) {
            candidates = filtered
            hasLoadedCandidates = true
        }
    }

    // Read candidates in the outer composition scope so this composable subscribes
    // before LaunchedEffect runs; otherwise ModalBottomSheet's initial subcomposition
    // can miss an async update that finishes before the dialog window first composes.
    val currentCandidates = candidates

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        paneTitleText = stringResource(R.string.bom_wardrobe_picker_pane_title),
        modifier = Modifier.testTag("bom_wardrobe_picker_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedSlot?.let { slot ->
                            stringResource(R.string.bom_wardrobe_picker_add_slot, stringResource(slot.labelRes()))
                        } ?: stringResource(R.string.bom_wardrobe_picker_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.bom_wardrobe_compatible_items,
                            currentCandidates.size,
                            currentCandidates.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                ThemedIconButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("bom_wardrobe_close"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.bom_wardrobe_picker_close_cd))
                }
            }

            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(stringResource(R.string.bom_wardrobe_search_label)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        ThemedIconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.bom_wardrobe_clear_search_cd))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("bom_wardrobe_search"),
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                item(key = "slot_all") {
                    ThemedHudChip(
                        label = stringResource(R.string.bom_wardrobe_all_slots),
                        selected = selectedSlot == null && selectedCategory == LayerManagerCategory.ALL,
                        onClick = {
                            selectedSlot = null
                            selectedCategory = LayerManagerCategory.ALL
                        },
                        modifier = Modifier.testTag("bom_wardrobe_slot_all"),
                    )
                }
                items(BomLayerManagerLogic.displaySlotOrder(), key = { "slot_${it.name}" }) { slot ->
                    ThemedHudChip(
                        label = stringResource(slot.labelRes()),
                        selected = selectedSlot == slot,
                        onClick = {
                            if (selectedSlot == slot) {
                                selectedSlot = null
                                selectedCategory = LayerManagerCategory.ALL
                            } else {
                                selectedSlot = slot
                            }
                        },
                        modifier = Modifier.testTag("bom_wardrobe_slot_${slot.rlvaName}"),
                    )
                }
            }

            if (unloadedFolders.isNotEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.subtleContainerTint(ContainerTone.SECONDARY),
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = cs.secondary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.bom_wardrobe_unloaded_folders,
                                    unloadedFolders.size,
                                    unloadedFolders.size,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = stringResource(R.string.bom_wardrobe_unloaded_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        if (fetchingFolders) {
                            CrystalLoader(modifier = Modifier.size(20.dp), variant = CrystalLoaderVariant.Inline)
                        } else {
                            ThemedButton(
                                variant = ThemedButtonVariant.OUTLINED,
                                onClick = {
                                    scope.launch {
                                        fetchingFolders = true
                                        fetchMessage = null
                                        try {
                                            var firstErr: String? = null
                                            for (folderId in unloadedFolders) {
                                                val err = executeInventoryFolderFetch(
                                                    context.getString(R.string.bom_wardrobe_error_load_folder),
                                                ) {
                                                    host.session.fetchInventoryFolder(folderId)
                                                }
                                                if (firstErr == null && err != null) firstErr = err
                                            }
                                            fetchMessage = firstErr ?: context.getString(R.string.bom_wardrobe_status_synced_folders)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } finally {
                                            fetchingFolders = false
                                        }
                                    }
                                },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("bom_fetch_wardrobe_folders"),
                            ) {
                                Text(stringResource(R.string.bom_wardrobe_fetch_button))
                            }
                        }
                    }
                }
            }

            fetchMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.primary,
                    modifier = Modifier.linkpointPoliteStatus(),
                )
            }

            if (currentCandidates.isEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (unloadedFolders.isNotEmpty()) {
                                R.string.bom_wardrobe_empty_unloaded
                            } else {
                                R.string.bom_wardrobe_empty
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(currentCandidates, key = { "pick_${it.item.id}" }) { candidate ->
                        WardrobeCandidateRow(
                            candidate = candidate,
                            actionsEnabled = wearEnabled,
                            onAddLayer = { onWearItem(candidate.item, false) },
                            onReplaceSlot = { onWearItem(candidate.item, true) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WardrobeCandidateRow(
    candidate: InventoryWardrobeCandidate,
    onAddLayer: () -> Unit,
    onReplaceSlot: () -> Unit,
    actionsEnabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val canStack = candidate.wearableType?.allowsMultipleLayers == true
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (candidate.isAlreadyWorn) cs.subtleContainerTint(ContainerTone.PRIMARY) else cs.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (candidate.isAlreadyWorn) cs.primary.copy(alpha = 0.55f) else cs.outlineVariant.copy(alpha = 0.45f),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = candidate.resolvedName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${candidate.typeBadgeLabel} · ${candidate.folderBreadcrumb}",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (candidate.isAlreadyWorn) {
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = cs.primaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(12.dp), tint = cs.onPrimaryContainer)
                            Text(
                                stringResource(R.string.bom_wardrobe_badge_worn),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onPrimaryContainer,
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canStack) {
                    ThemedButton(
                        variant = ThemedButtonVariant.OUTLINED,
                        enabled = actionsEnabled,
                        onClick = onReplaceSlot,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("bom_pick_replace_${candidate.item.id}"),
                    ) {
                        Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.bom_wardrobe_replace_slot))
                    }
                    ThemedButton(
                        onClick = onAddLayer,
                        enabled = actionsEnabled && !candidate.isAlreadyWorn,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("bom_pick_add_${candidate.item.id}"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            stringResource(
                                if (candidate.isAlreadyWorn) R.string.bom_wardrobe_layer_worn else R.string.bom_layer_add_layer,
                            ),
                        )
                    }
                } else {
                    ThemedButton(
                        onClick = if (candidate.isAttachableObject) onAddLayer else onReplaceSlot,
                        enabled = actionsEnabled && !candidate.isAlreadyWorn,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("bom_pick_wear_${candidate.item.id}"),
                    ) {
                        Icon(Icons.Filled.Checkroom, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            stringResource(
                                when {
                                    candidate.isAlreadyWorn -> R.string.bom_wardrobe_status_active
                                    candidate.isAttachableObject -> R.string.bom_layer_attach_mesh
                                    else -> R.string.bom_wardrobe_action_wear
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}
