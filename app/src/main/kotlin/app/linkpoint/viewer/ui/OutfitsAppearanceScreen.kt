package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AttachmentPoints
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.ShapeSliderSpec
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearableTextureSlotSpec
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.PredictiveBackContentHost
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.SliderValueUnit
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedEntityIconButton
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedLabeledSlider
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.showUndoSnackbar
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

/**
 * Resolve the worn attachment point label (e.g. `"Chest"` or `"HUD Top Right"`) for a COF
 * attachment item by correlating its inventory UUID against live scene objects via `AttachItemID`.
 * Falls back to [fallback] (`"Attachment"`) when the scene object has not arrived yet.
 */
internal fun resolveWornAttachmentLabel(
    item: InventoryItem,
    scene: SceneStore,
    fallback: String,
): String {
    val targetId = item.assetId ?: item.id
    val liveObj =
        scene.findByAttachItemId(targetId)
            ?: if (item.id != targetId) scene.findByAttachItemId(item.id) else null
    val pt = liveObj?.attachmentPoint ?: 0
    return if (pt > 0) AttachmentPoints.nameOf(pt) else fallback
}

/**
 * Runs an outfit Wear/Add coroutine action at the UI boundary so recoverable inventory or network
 * failures surface a clean status message instead of crashing uncaught on the main thread.
 */
internal suspend fun executeOutfitWearAction(
    folderName: String,
    replace: Boolean,
    action: suspend () -> Any,
): String = try {
    when (val res = action()) {
        is OutfitActionResult -> {
            InventoryActionLogic.formatOutfitActionResult(res) {
                if (replace) "Wearing $folderName" else "Added $folderName"
            }
        }

        true -> {
            if (replace) "Wearing $folderName" else "Added $folderName"
        }

        false -> {
            "Blocked by RLVa"
        }

        else -> {
            if (replace) "Could not wear $folderName" else "Could not add $folderName"
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    e.message?.takeIf { it.isNotBlank() }
        ?: if (replace) "Could not wear $folderName" else "Could not add $folderName"
}

/**
 * Runs an inventory folder fetch at the UI boundary, rethrowing [CancellationException] and
 * returning a user-facing error message on failure (or `null` on success).
 */
internal suspend fun executeInventoryFolderFetch(
    fallbackError: String = "Could not load inventory folder.",
    fetch: suspend () -> Unit,
): String? = try {
    fetch()
    null
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    e.message?.takeIf { it.isNotBlank() } ?: fallbackError
}

/**
 * Batches the Current Outfit and My Outfits folder fetches into a single `FetchInventoryDescendents2`
 * request. When [loadedFolders] is provided, already-loaded folders are skipped; when `null`, all
 * non-null folders are refreshed.
 */
internal suspend fun fetchOutfitScreenFolders(
    cofId: UUID?,
    myOutfitsId: UUID?,
    loadedFolders: Set<UUID>?,
    fallbackError: String = "Could not load outfit folders.",
    fetchFolders: suspend (List<UUID>) -> Unit,
): String? {
    val folderIds =
        buildList {
            if (cofId != null && (loadedFolders == null || cofId !in loadedFolders)) add(cofId)
            if (myOutfitsId != null && (loadedFolders == null || myOutfitsId !in loadedFolders)) add(myOutfitsId)
        }
    if (folderIds.isEmpty()) return null
    return executeInventoryFolderFetch(fallbackError) {
        fetchFolders(folderIds)
    }
}

/**
 * Runs a Shape save-and-sync coroutine action at the UI boundary so disconnected states or
 * unexpected exceptions never crash the main thread while [CancellationException] still propagates.
 */
internal suspend fun executeShapeSyncAction(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save and sync your shape.",
    action: suspend () -> Boolean,
): String? = if (!isConnected) {
    disconnectedError
} else {
    try {
        val _ = action()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message?.takeIf { it.isNotBlank() } ?: "Shape sync failed."
    }
}

/**
 * Outcome of an in-place wearable save action at the UI boundary: [saved] is true only when
 * the confirmed save completes without throwing or transitioning [AppearanceSyncState] to `Failed`.
 */
internal data class WearableSaveUiOutcome(
    val saved: Boolean,
    val errorMessage: String? = null,
)

/**
 * Runs an in-place wearable save action at the UI boundary so metadata hydration errors,
 * unconfirmed simulator updates, or failed appearance sync states surface an error banner
 * instead of a false "Saved" status while still propagating [CancellationException].
 */
internal suspend fun executeWearableInPlaceSave(
    isConnected: Boolean,
    disconnectedError: String = "Disconnected from grid. Reconnect to save your wearable.",
    clearSyncStatus: () -> Unit = {},
    currentSyncState: () -> AppearanceSyncState = { AppearanceSyncState.Idle },
    action: suspend () -> Unit,
): WearableSaveUiOutcome {
    if (!isConnected) {
        return WearableSaveUiOutcome(saved = false, errorMessage = disconnectedError)
    }
    clearSyncStatus()
    return try {
        action()
        val failed = currentSyncState() as? AppearanceSyncState.Failed
        if (failed != null) {
            WearableSaveUiOutcome(
                saved = false,
                errorMessage = failed.message.takeIf { it.isNotBlank() } ?: "Could not save wearable",
            )
        } else {
            WearableSaveUiOutcome(saved = true)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        WearableSaveUiOutcome(
            saved = false,
            errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Could not save wearable",
        )
    }
}

/**
 * Runs a BoM / avatar rebake or wearable action safely at the UI boundary without throwing
 * uncaught exceptions when disconnected.
 */
internal fun executeRebakeAction(
    isConnected: Boolean,
    disconnectedError: String = "Not connected to a grid.",
    action: () -> Unit,
): String? = if (!isConnected) {
    disconnectedError
} else {
    try {
        action()
        null
    } catch (e: Exception) {
        e.message?.takeIf { it.isNotBlank() } ?: "Rebake unavailable."
    }
}

/**
 * **Outfits & Appearance Editor**:
 * - Tab 0: **Outfits & Worn** (`My Outfits` 1-tap Wear/Add + `Current Outfit` live Detach)
 * - Tab 1: **Appearance** (Body Shape, Skin, Hair, Eyes, worn Clothing/BoM layers, and Live 3D Preview launcher to [BodyShapeStudioSheet])
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutfitsAppearanceScreen(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val subViewSelections by host.subViews.activeSubViews.collectAsState()
    val activeSubView = subViewSelections[ScreenSubViewRegistry.SCREEN_OUTFITS] ?: "outfits"
    var focusShapeSlotNonce by remember { mutableIntStateOf(0) }
    var showLayerManager by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        when (activeSubView) {
            "outfits" -> if (showLayerManager) {
                PredictiveBackContentHost(
                    enabled = true,
                    onBack = { showLayerManager = false },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    BomLayerManagerTab(
                        host = host,
                        onBackToOutfits = { showLayerManager = false },
                    )
                }
            } else {
                OutfitsAndWornTab(
                    host = host,
                    onOpenBodyShape = {
                        focusShapeSlotNonce++
                        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "appearance")
                    },
                    onOpenLayerManager = { showLayerManager = true },
                )
            }

            else -> AppearanceEditorTab(
                host = host,
                focusShapeSlotNonce = focusShapeSlotNonce,
            )
        }
    }
}

private enum class QuickStripAction {
    REMOVE_ALL_CLOTHES,
    DETACH_ALL_ATTACHMENTS,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutfitsAndWornTab(
    host: ViewerHost,
    onOpenBodyShape: () -> Unit,
    onOpenLayerManager: () -> Unit,
) {
    val inv by host.session.inventory.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var loading by remember { mutableStateOf(false) }
    var savingInPlace by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSaveOutfit by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var deleteTarget by remember { mutableStateOf<app.linkpoint.core.model.InventoryFolder?>(null) }
    var confirmStripAction by remember { mutableStateOf<QuickStripAction?>(null) }
    var expandedOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }
    var loadingOutfitIds by remember { mutableStateOf<Set<UUID>>(emptySet()) }

    val cofId = host.session.currentOutfitFolderId()
    val myOutfitsId = host.session.myOutfitsFolderId()
    val activeBaseOutfitId = remember(inv, cofId) { host.session.activeBaseOutfitFolderId() }
    val attachmentFallbackLabel = stringResource(R.string.settings_outfits_appearance_attachment)
    val loadContentsFailedMsg = stringResource(R.string.outfits_load_contents_failed)
    val updateInPlaceFallbackMsg = stringResource(R.string.outfits_update_in_place_fallback_success)
    val removeAllClothesFallbackMsg = stringResource(R.string.outfits_remove_all_clothes_fallback_success)
    val detachAllFallbackMsg = stringResource(R.string.outfits_detach_all_fallback_success)

    LaunchedEffect(
        cofId,
        myOutfitsId,
        cofId != null && cofId in inv.loaded,
        myOutfitsId != null && myOutfitsId in inv.loaded,
    ) {
        loading = true
        try {
            val fetchError =
                fetchOutfitScreenFolders(
                    cofId = cofId,
                    myOutfitsId = myOutfitsId,
                    loadedFolders = inv.loaded,
                    fallbackError = "Could not load outfit folders.",
                    fetchFolders = host.session::fetchInventoryFolders,
                )
            if (fetchError != null) status = fetchError
        } finally {
            loading = false
        }
    }

    val wornItems = cofId?.let { inv.items[it] }.orEmpty()
    val wornWearablesList =
        remember(wornWearables) {
            wornWearables.entries
                .sortedBy { it.key.code }
                .flatMap { it.value }
        }
    val wornWearableItemIds =
        remember(wornWearablesList) {
            wornWearablesList.map { it.itemId }.toSet()
        }
    val wornAttachments =
        remember(inv, wornItems, wornWearableItemIds) {
            wornItems.filter { item ->
                val effType = inv.effectiveAssetType(item)
                val targetId = inv.linkTargetId(item)
                effType != InventoryActionLogic.ASSET_LINK_FOLDER &&
                    item.id !in wornWearableItemIds &&
                    targetId !in wornWearableItemIds &&
                    (item.assetId == null || item.assetId !in wornWearableItemIds) &&
                    !InventoryActionLogic.isWearable(inv, item) &&
                    !host.session.isWearableItem(item, inv)
            }
        }
    val totalCurrentlyWorn = wornWearablesList.size + wornAttachments.size
    val outfitFolders = myOutfitsId?.let { inv.children(it) }.orEmpty()
    val filteredOutfitFolders =
        remember(outfitFolders, inv, searchQuery) {
            InventoryActionLogic.filterSavedOutfits(outfitFolders, inv, searchQuery)
        }
    val filteredWornWearables =
        remember(wornWearablesList, searchQuery) {
            InventoryActionLogic.filterWornWearables(wornWearablesList, searchQuery)
        }
    val filteredWornAttachments =
        remember(wornAttachments, searchQuery, attachmentFallbackLabel) {
            InventoryActionLogic.filterWornAttachments(wornAttachments, searchQuery) { item ->
                resolveWornAttachmentLabel(item, host.session.scene, attachmentFallbackLabel)
            }
        }
    val filteredCurrentlyWornCount = filteredWornWearables.size + filteredWornAttachments.size
    val hasRemovableClothes =
        remember(wornWearablesList) {
            wornWearablesList.any { !it.isMandatoryBodyPart }
        }
    val hasDetachableAttachments = wornAttachments.isNotEmpty() || wornAttachmentIds.isNotEmpty()
    val isSearchActive = searchQuery.isNotBlank()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "outfits_header") {
            ThemedToolPanel(
                title = "Outfits & Currently Worn",
                subtitle = "Save, rename, wear saved outfits, manage BoM layers & rebake textures",
                headerActions = {
                    IconButton(
                        onClick = {
                            scope.launch {
                                loading = true
                                try {
                                    val fetchError =
                                        fetchOutfitScreenFolders(
                                            cofId = cofId,
                                            myOutfitsId = myOutfitsId,
                                            loadedFolders = null,
                                            fallbackError = "Could not refresh outfit folders.",
                                            fetchFolders = host.session::fetchInventoryFolders,
                                        )
                                    if (fetchError != null) status = fetchError
                                } finally {
                                    loading = false
                                }
                            }
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ).testTag("outfits_refresh_button"),
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Refresh outfits",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_save_in_place),
                        icon = Icons.Filled.Save,
                        active = true,
                        enabled = activeBaseOutfitId != null && isConnected && !savingInPlace,
                        accessibilityLabel = stringResource(R.string.outfits_save_in_place_cd),
                        onClick = {
                            val targetId = activeBaseOutfitId ?: return@ThemedHudChip
                            scope.launch {
                                savingInPlace = true
                                try {
                                    val res = host.session.updateCurrentOutfitInPlace(targetId)
                                    status =
                                        InventoryActionLogic.formatOutfitActionResult(res) { ok ->
                                            ok.detail?.takeIf { it.isNotBlank() } ?: updateInPlaceFallbackMsg
                                        }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = e.message?.takeIf { it.isNotBlank() } ?: "Save failed"
                                } finally {
                                    savingInPlace = false
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_save_in_place_button"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_save_as),
                        icon = Icons.Filled.SaveAs,
                        enabled = isConnected,
                        accessibilityLabel = stringResource(R.string.outfits_save_as_cd),
                        onClick = { showSaveOutfit = true },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_save_as_button"),
                    )
                    ThemedHudChip(
                        label = "BoM Layers",
                        icon = Icons.Filled.Layers,
                        accessibilityLabel = "Open BoM & Clothing Layer Manager",
                        onClick = onOpenLayerManager,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfits_tab_layers"),
                    )
                }
                ThemedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.outfits_search_placeholder)) },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon =
                    if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier =
                                Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("outfits_search_clear"),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.outfits_search_clear_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth().worldTextInputFocus(host.worldInput).testTag("outfits_search_field"),
                )
                if (loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.linkpointPoliteStatus("Syncing outfit folders…", mergeDescendants = true),
                    ) {
                        CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                        Text(
                            stringResource(R.string.settings_outfits_appearance_syncing_outfit_folders),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                status?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                        modifier = Modifier.linkpointPoliteStatus(),
                    )
                }
            }
        }

        item(key = "bom_status") {
            BomWearablesStatusCard(
                host = host,
                wornItems = wornItems,
                onRebake = {
                    val err =
                        executeRebakeAction(isConnected = isConnected) {
                            host.session.rebakeAvatarTextures()
                        }
                    if (err != null) {
                        status = err
                    }
                },
                onTakeOffWearable = { itemId, _, itemName ->
                    val res = host.session.takeOffWearableItemResult(itemId)
                    status = InventoryActionLogic.formatOutfitActionResult(res) { "Took off $itemName" }
                },
                onOpenBodyShape = onOpenBodyShape,
                onManageLayers = onOpenLayerManager,
                onStatusMessage = { status = it },
            )
        }

        item(key = "avatar_health_shortcut") {
            ThemedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.HealthAndSafety,
                        contentDescription = null,
                        tint = cs.primary,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.world_avatar_health_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.outfits_avatar_health_card_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    ThemedButton(
                        onClick = {
                            host.requestAppNavigation(
                                tab = "WORLD",
                                clearMoreScreen = true,
                                worldTool = "AVATAR_HEALTH",
                            )
                        },
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("outfits_open_avatar_health_button"),
                    ) {
                        Text(stringResource(R.string.outfits_avatar_health_open_button))
                    }
                }
            }
        }

        item(key = "sec_saved_outfits") {
            val savedTitle =
                if (isSearchActive) {
                    "Saved Outfits (${filteredOutfitFolders.size}/${outfitFolders.size})"
                } else {
                    "Saved Outfits (${outfitFolders.size})"
                }
            ThemedSectionTitle(savedTitle)
        }
        if (filteredOutfitFolders.isEmpty() && !loading) {
            item(key = "no_saved_outfits") {
                Text(
                    when {
                        myOutfitsId == null -> "No My Outfits folder received yet."
                        isSearchActive && outfitFolders.isNotEmpty() -> stringResource(R.string.outfits_no_matching_saved)
                        else -> "No saved outfit folders found."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
        items(filteredOutfitFolders, key = { "outfit_${it.id}" }) { folder ->
            val isActiveOutfit = folder.id == activeBaseOutfitId
            val isExpanded = folder.id in expandedOutfitIds
            val isLoadingContents = folder.id in loadingOutfitIds
            ThemedCard(
                modifier = Modifier.fillMaxWidth().testTag("outfit_card_${folder.id}"),
                border = if (isActiveOutfit) BorderStroke(2.dp, cs.primary) else null,
                accentBarColor = if (isActiveOutfit) cs.primary else null,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button) {
                                if (isExpanded) {
                                    expandedOutfitIds = expandedOutfitIds - folder.id
                                } else {
                                    expandedOutfitIds = expandedOutfitIds + folder.id
                                    if (folder.id !in inv.loaded && folder.id !in loadingOutfitIds) {
                                        loadingOutfitIds = loadingOutfitIds + folder.id
                                        scope.launch {
                                            try {
                                                val err =
                                                    executeInventoryFolderFetch(loadContentsFailedMsg) {
                                                        host.session.fetchInventoryFolders(listOf(folder.id))
                                                    }
                                                if (err != null) status = err
                                            } finally {
                                                loadingOutfitIds = loadingOutfitIds - folder.id
                                            }
                                        }
                                    }
                                }
                            }.testTag("outfit_expand_${folder.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Filled.Folder, contentDescription = "Folder", tint = cs.primary)
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isActiveOutfit) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isActiveOutfit) {
                            Surface(
                                shape = MaterialTheme.shapes.extraSmall,
                                color = cs.primaryContainer,
                                modifier = Modifier.testTag("outfit_active_badge_${folder.id}"),
                            ) {
                                Text(
                                    text = stringResource(R.string.outfits_active_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Icon(
                            imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription =
                            stringResource(
                                if (isExpanded) R.string.outfits_collapse_contents_cd else R.string.outfits_expand_contents_cd,
                            ),
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (isExpanded) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        if (isLoadingContents) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(vertical = 4.dp).testTag("outfit_contents_loading_${folder.id}"),
                            ) {
                                CrystalLoader(modifier = Modifier.size(14.dp), variant = CrystalLoaderVariant.Inline)
                                Text(
                                    text = stringResource(R.string.outfits_loading_contents),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        } else {
                            val folderContents =
                                remember(inv, folder.id) {
                                    inv.items[folder.id]
                                        .orEmpty()
                                        .filter { it.assetType != InventoryActionLogic.ASSET_LINK_FOLDER }
                                }
                            if (folderContents.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.outfits_empty_contents),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 2.dp),
                                )
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth().testTag("outfit_contents_${folder.id}"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    folderContents.forEach { contentItem ->
                                        val resolvedName = inv.resolveItem(contentItem).name.ifBlank { contentItem.name }
                                        val resolvedTypeLabel = InventoryActionLogic.resolveOutfitContentLabel(inv, contentItem)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = resolvedName,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Text(
                                                text = resolvedTypeLabel,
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
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedHudChip(
                            label = "Wear",
                            icon = Icons.Filled.Checkroom,
                            active = true,
                            accessibilityLabel =
                            AccessibleControlsDefaults.formatEntityActionLabel(
                                "Wear",
                                folder.name,
                            ),
                            onClick = {
                                scope.launch {
                                    status =
                                        executeOutfitWearAction(folder.name, replace = true) {
                                            host.session.wearOutfitFolderResult(folder.id, replace = true)
                                        }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfit_wear_${folder.id}"),
                        )
                        ThemedHudChip(
                            label = "Add",
                            accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel("Add", folder.name),
                            onClick = {
                                scope.launch {
                                    status =
                                        executeOutfitWearAction(folder.name, replace = false) {
                                            host.session.wearOutfitFolderResult(folder.id, replace = false)
                                        }
                                }
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("outfit_add_${folder.id}"),
                        )
                        ThemedEntityIconButton(
                            icon = Icons.Filled.Edit,
                            actionLabel = "Rename outfit",
                            entityName = folder.name,
                            iconSize = 18.dp,
                            onClick = { renameTarget = folder },
                            modifier =
                            Modifier
                                .defaultMinSize(
                                    minWidth = 48.dp,
                                    minHeight = 48.dp,
                                ).testTag("outfit_rename_${folder.id}"),
                        )
                        ThemedEntityIconButton(
                            icon = Icons.Filled.Delete,
                            actionLabel = "Delete outfit",
                            entityName = folder.name,
                            tint = cs.error,
                            iconSize = 18.dp,
                            onClick = { deleteTarget = folder },
                            modifier =
                            Modifier
                                .defaultMinSize(
                                    minWidth = 48.dp,
                                    minHeight = 48.dp,
                                ).testTag("outfit_delete_${folder.id}"),
                        )
                    }
                }
            }
        }

        item(key = "sec_currently_worn") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val wornTitle =
                    if (isSearchActive) {
                        "Currently Worn ($filteredCurrentlyWornCount/$totalCurrentlyWorn)"
                    } else {
                        "Currently Worn ($totalCurrentlyWorn)"
                    }
                ThemedSectionTitle(wornTitle)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_remove_all_clothes),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = isConnected && hasRemovableClothes,
                        onClick = { confirmStripAction = QuickStripAction.REMOVE_ALL_CLOTHES },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("outfits_remove_all_clothes_button"),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.outfits_detach_all),
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = isConnected && hasDetachableAttachments,
                        onClick = { confirmStripAction = QuickStripAction.DETACH_ALL_ATTACHMENTS },
                        modifier =
                        Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("outfits_detach_all_button"),
                    )
                }
            }
        }
        if (filteredCurrentlyWornCount == 0 && !loading) {
            item(key = "no_worn_items") {
                Text(
                    when {
                        cofId == null -> "Current Outfit Folder not available yet."
                        isSearchActive && totalCurrentlyWorn > 0 -> stringResource(R.string.outfits_no_matching_worn)
                        else -> "No wearables or attachments currently worn."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
        items(filteredWornWearables, key = { "worn_wearable_${it.wearableType.code}_${it.itemId}" }) { worn ->
            val label = worn.name.ifBlank { worn.wearableType.label }
            val isRequiredBodyPart = worn.isMandatoryBodyPart
            val slotLayers = wornWearables[worn.wearableType].orEmpty()
            val layerIndex = slotLayers.indexOfFirst { it.itemId == worn.itemId }
            val slotSubtitle =
                when {
                    isRequiredBodyPart -> "${worn.wearableType.label} · Required body part"
                    slotLayers.size > 1 && layerIndex >= 0 -> "${worn.wearableType.label} · Layer ${layerIndex + 1}"
                    else -> worn.wearableType.label
                }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = slotSubtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ThemedHudChip(
                        label = "Take Off",
                        icon = Icons.Filled.RemoveCircleOutline,
                        enabled = !isRequiredBodyPart,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel("Take Off", label),
                        onClick = {
                            val res = host.session.takeOffWearableItemResult(worn.itemId)
                            status = InventoryActionLogic.formatOutfitActionResult(res) { "Took off $label" }
                        },
                        modifier =
                        Modifier
                            .defaultMinSize(
                                minHeight = 48.dp,
                            ).testTag("worn_takeoff_${worn.wearableType.name.lowercase()}_${worn.itemId}"),
                    )
                }
            }
        }
        items(filteredWornAttachments, key = { "worn_${it.id}" }) { item ->
            val fallbackLabel = attachmentFallbackLabel
            val resolvedSlotLabel = resolveWornAttachmentLabel(item, host.session.scene, fallbackLabel)
            val resolvedPointName = if (resolvedSlotLabel != fallbackLabel) resolvedSlotLabel.lowercase() else ""
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = resolvedSlotLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("cof_attachment_slot_${item.id}"),
                        )
                    }
                    ThemedHudChip(
                        label = "Take Off",
                        icon = Icons.Filled.RemoveCircleOutline,
                        accessibilityLabel = AccessibleControlsDefaults.formatEntityActionLabel("Take Off", item.name),
                        onClick = {
                            val targetId = inv.linkTargetId(item)
                            val pointName =
                                resolvedPointName.ifEmpty {
                                    host.session.resolveAttachmentPointName(targetId).orEmpty()
                                }
                            val res = host.session.detachInventoryItemResult(targetId, pointName)
                            status = InventoryActionLogic.formatOutfitActionResult(res) { "Detached ${item.name}" }
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("cof_detach_${item.id}"),
                    )
                }
            }
        }
    }

    if (showSaveOutfit) {
        SaveOutfitDialog(
            host = host,
            onDismiss = { showSaveOutfit = false },
            onSave = { outfitName ->
                showSaveOutfit = false
                scope.launch {
                    try {
                        val result = host.session.saveCurrentOutfitResult(outfitName)
                        status = InventoryActionLogic.formatSaveOutfitResult(result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = e.message?.takeIf { it.isNotBlank() } ?: "Save failed"
                    }
                }
            },
        )
    }

    val pendingRename = renameTarget
    if (pendingRename != null) {
        RenameOutfitDialog(
            host = host,
            initialName = pendingRename.name,
            onDismiss = { renameTarget = null },
            onRename = { newName ->
                val target = pendingRename
                renameTarget = null
                scope.launch {
                    try {
                        val res = host.session.renameInventoryFolderResult(target.id, newName)
                        status = InventoryActionLogic.formatOutfitActionResult(res) { "Renamed outfit to \"$newName\"" }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = e.message?.takeIf { it.isNotBlank() } ?: "Could not rename outfit"
                    }
                }
            },
        )
    }

    val pendingDelete = deleteTarget
    if (pendingDelete != null) {
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_delete, pendingDelete.name),
            onDismissRequest = { deleteTarget = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        val target = pendingDelete
                        deleteTarget = null
                        scope.launch {
                            try {
                                val res = host.session.deleteInventoryFolderResult(target.id)
                                status =
                                    InventoryActionLogic.formatOutfitActionResult(
                                        res,
                                    ) { "Deleted outfit \"${target.name}\"" }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status =
                                    e.message?.takeIf { it.isNotBlank() }
                                        ?: "Could not delete outfit \"${target.name}\""
                            }
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("delete_outfit_confirm"),
                ) { Text(stringResource(R.string.settings_outfits_appearance_delete_2)) }
            },
            dismissButton = {
                ThemedButton(onClick = {
                    deleteTarget = null
                }, variant = ThemedButtonVariant.TEXT) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
        ) {
            Text(stringResource(R.string.settings_outfits_appearance_removes_this_outfit_folder_and))
        }
    }

    val pendingStrip = confirmStripAction
    if (pendingStrip != null) {
        val isClothes = pendingStrip == QuickStripAction.REMOVE_ALL_CLOTHES
        ThemedDialog(
            title =
            stringResource(
                if (isClothes) {
                    R.string.outfits_remove_all_clothes_confirm_title
                } else {
                    R.string.outfits_detach_all_confirm_title
                },
            ),
            onDismissRequest = { confirmStripAction = null },
            confirmButton = {
                ThemedButton(
                    onClick = {
                        confirmStripAction = null
                        val res =
                            if (isClothes) {
                                host.session.removeAllClothesResult()
                            } else {
                                host.session.detachAllAttachmentsResult(includeHuds = false)
                            }
                        val fallback = if (isClothes) removeAllClothesFallbackMsg else detachAllFallbackMsg
                        status =
                            InventoryActionLogic.formatOutfitActionResult(res) { ok ->
                                ok.detail?.takeIf { it.isNotBlank() } ?: fallback
                            }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("quick_strip_confirm_button"),
                ) {
                    Text(
                        stringResource(
                            if (isClothes) R.string.outfits_remove_all_clothes else R.string.outfits_detach_all,
                        ),
                    )
                }
            },
            dismissButton = {
                ThemedButton(
                    onClick = { confirmStripAction = null },
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) { Text(stringResource(R.string.settings_cache_settings_cancel)) }
            },
        ) {
            Text(
                stringResource(
                    if (isClothes) {
                        R.string.outfits_remove_all_clothes_confirm_body
                    } else {
                        R.string.outfits_detach_all_confirm_body
                    },
                ),
            )
        }
    }
}

@Composable
private fun AppearanceEditorTab(
    host: ViewerHost,
    focusShapeSlotNonce: Int = 0,
) {
    val selfId = host.session.selfId
    val ctx = LocalContext.current
    val hostSnack = LocalSnackbarHostState.current
    val fallbackSnack = remember { SnackbarHostState() }
    val snack = hostSnack ?: fallbackSnack
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val hoverHeight by host.localHoverHeight.collectAsState()
    val connState by host.session.state.collectAsState()
    val syncState by host.session.appearanceSyncState.collectAsState()
    val wornWearables by host.session.wornWearables.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val isConnected = connState == ConnectionState.CONNECTED
    val isSyncActive = syncState.isActive
    val disconnectedMessage = stringResource(R.string.settings_outfits_appearance_shape_disconnected)

    val baseSlots =
        remember {
            listOf(WearableType.SHAPE, WearableType.SKIN, WearableType.HAIR, WearableType.EYES)
        }
    val availableSlots =
        remember(wornWearables) {
            val wornClothing =
                wornWearables.entries
                    .asSequence()
                    .filter { (slot, layers) -> !slot.isBodyPart && layers.isNotEmpty() }
                    .map { it.key }
                    .sortedBy { it.code }
                    .toList()
            baseSlots + wornClothing
        }

    var selectedSlot by rememberSaveable { mutableStateOf(WearableType.SHAPE) }
    LaunchedEffect(focusShapeSlotNonce) {
        if (focusShapeSlotNonce > 0) {
            selectedSlot = WearableType.SHAPE
        }
    }
    LaunchedEffect(availableSlots) {
        if (selectedSlot !in availableSlots) {
            selectedSlot = WearableType.SHAPE
        }
    }

    val editorState by host.appearanceDraft.state.collectAsState()
    LaunchedEffect(selfId) {
        host.appearanceDraft.bindSelfId(selfId, host.session.scene.avatarAppearance(selfId))
    }
    LaunchedEffect(selfId, appearanceRevision) {
        val latest = host.session.scene.avatarAppearance(selfId)
        host.appearanceDraft.onAppearanceUpdate(selfId, latest)
    }
    val params = editorState.params
    val isMale = editorState.isMale
    val shapeCategories = remember { VisualParams.SHAPE_CATEGORIES }
    var selectedShapeCategory by rememberSaveable { mutableStateOf(shapeCategories.firstOrNull() ?: "Body") }
    var shapeSearchQuery by rememberSaveable { mutableStateOf("") }

    var loadRetryNonce by remember { mutableStateOf(0) }
    var savingWearable by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showSaveCopyDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var copyNameDraft by remember { mutableStateOf("") }
    var pickingTextureSlot by remember { mutableStateOf<WearableTextureSlotSpec?>(null) }
    var manualTextureUuid by remember { mutableStateOf("") }

    val wornShapeItem = remember(inv, wornWearables) { host.session.wornShapeInventoryItem(inv) }
    val defaultNewShapeName =
        remember(wornShapeItem, wornWearables) {
            val base =
                wornShapeItem?.name?.takeIf { it.isNotBlank() }
                    ?: wornWearables[WearableType.SHAPE]?.firstOrNull()?.name?.takeIf { it.isNotBlank() }
                    ?: "My Shape"
            "$base (Edited)".take(63)
        }

    var selectedLayerIds by remember { mutableStateOf<Map<WearableType, UUID>>(emptyMap()) }
    val slotLayers = wornWearables[selectedSlot].orEmpty()
    val selectedLayerId = selectedLayerIds[selectedSlot]
    val wornEntry = slotLayers.firstOrNull { it.itemId == selectedLayerId } ?: slotLayers.lastOrNull()
    val wornItemId = wornEntry?.itemId
    val wornAssetId = wornEntry?.assetId

    LaunchedEffect(selectedSlot, wornItemId, wornAssetId, loadRetryNonce) {
        if (host.appearanceDraft.state.value.isSlotDirty(selectedSlot, wornItemId)) return@LaunchedEffect
        host.appearanceDraft.onWearableLoading(selectedSlot, wornItemId)
        errorMessage = null
        var failureReason: String? = null
        val loaded =
            try {
                host.session.fetchWornWearable(selectedSlot, wornItemId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failureReason = e.message?.takeIf { it.isNotBlank() }
                null
            }
        if (loaded != null) {
            host.appearanceDraft.onWearableLoaded(selectedSlot, loaded, wornItemId)
        } else {
            host.appearanceDraft.onWearableLoadFailed(selectedSlot, failureReason, wornItemId)
        }
    }

    val slotLoadState = editorState.loadStateFor(selectedSlot, wornItemId)
    val loadingWearable = slotLoadState is WearableLoadState.Loading
    val wearableLoadFailed = slotLoadState is WearableLoadState.LoadFailed
    val activeWearable = editorState.activeWearableFor(selectedSlot, wornItemId)
    val isSlotDirty = editorState.isSlotDirty(selectedSlot, wornItemId)
    val canModify =
        wornEntry != null &&
            host.session.canModifyWearable(selectedSlot, wornItemId) &&
            (activeWearable?.permissions?.isModifiable != false)
    val canSaveInPlace =
        BodyShapeEditorLogic.canSaveWearableInPlace(
            loadState = slotLoadState,
            isSlotDirty = isSlotDirty,
            canModify = canModify,
            hasRequiredCap = isConnected && host.session.canSaveWearableInPlace(selectedSlot, wornItemId),
            saving = savingWearable,
            syncActive = isSyncActive,
        )

    fun applyPreview(
        nextWearable: LLWearable?,
        nextParams: ByteArray,
        editedSpec: ShapeSliderSpec? = null,
    ) {
        host.appearanceDraft.onWearableEdited(selectedSlot, nextWearable, nextParams, wornItemId)
        statusMessage = null
        errorMessage = null
        applyShapePreviewToScene(
            host = host,
            selfId = selfId,
            nextParams = nextParams,
            editedSpec = editedSpec,
            authoritative = false,
        )
    }

    fun launchShapeSync(
        saveAsNew: Boolean,
        newName: String? = null,
    ) {
        if (isSyncActive || savingWearable) return
        if (!saveAsNew && slotLoadState !is WearableLoadState.Loaded) return
        statusMessage = null
        errorMessage = null
        savingWearable = true
        host.appearanceDraft.onSyncStarted()
        scope.launch {
            try {
                var syncedOk = false
                val err =
                    executeShapeSyncAction(
                        isConnected = isConnected,
                        disconnectedError = disconnectedMessage,
                    ) {
                        syncedOk =
                            host.session.saveAndSyncShape(
                                visualParams = host.appearanceDraft.state.value.params.copyOf(),
                                saveAsNew = saveAsNew,
                                newShapeName = newName,
                            )
                        syncedOk
                    }
                if (err != null) {
                    errorMessage = err
                    host.appearanceDraft.onSyncFinishedWithError()
                } else if (syncedOk) {
                    host.appearanceDraft.onWearableSaved(WearableType.SHAPE, activeWearable, wornItemId)
                } else {
                    host.appearanceDraft.onSyncFinishedWithError()
                }
            } finally {
                savingWearable = false
            }
        }
    }

    fun discardCurrentSlot() {
        val slot = selectedSlot
        val itemId = wornItemId
        val current = host.appearanceDraft.state.value
        val previousWearable = current.activeWearableFor(slot, itemId)
        val previousParams = current.params.copyOf()
        val wasSlotDirty = current.isSlotDirty(slot, itemId)
        val nextState = host.appearanceDraft.onWearableDiscarded(slot, itemId)
        statusMessage = "Discarded unsaved changes"
        errorMessage = null
        applyShapePreviewToScene(host = host, selfId = selfId, nextParams = nextState.params)
        val msg = ctx.getString(R.string.settings_outfits_discard_slot_undo, slot.label)
        val undoLabel = ctx.getString(R.string.shell_undo_action)
        scope.launch {
            val _ = showUndoSnackbar(snack, msg, undoLabel) {
                val restored = host.appearanceDraft.restoreSlotSnapshot(
                    slot = slot,
                    previousWearable = previousWearable,
                    previousParams = previousParams,
                    wasSlotDirty = wasSlotDirty,
                    itemId = itemId,
                )
                statusMessage = ctx.getString(R.string.settings_outfits_restored_slot_edits, slot.label)
                errorMessage = null
                applyShapePreviewToScene(host = host, selfId = selfId, nextParams = restored.params)
            }
        }
    }

    val groupedSliders =
        remember(selectedSlot, isMale) {
            BodyShapeEditorLogic.groupedSlidersForSlot(selectedSlot, isMale)
        }
    val shapeSliderCount = remember(groupedSliders) { groupedSliders.values.sumOf { it.size } }
    val trimmedShapeQuery = shapeSearchQuery.trim()
    val visibleShapeSliders =
        remember(selectedSlot, selectedShapeCategory, trimmedShapeQuery, isMale) {
            BodyShapeEditorLogic.visibleSliders(
                slot = selectedSlot,
                selectedCategory = selectedShapeCategory,
                query = trimmedShapeQuery,
                isMale = isMale,
            )
        }
    val textureSlots = remember(selectedSlot) { VisualParams.textureSlotsFor(selectedSlot) }
    val inventoryTextures =
        remember(inv.items) {
            inv.items.values
                .asSequence()
                .flatten()
                .filter { it.assetType == 0 && it.assetId != null }
                .distinctBy { it.assetId }
                .sortedBy { it.name.lowercase() }
                .toList()
        }
    val textureNameByAssetId =
        remember(inventoryTextures) {
            inventoryTextures.associate { it.assetId!! to it.name }
        }

    val wearableDisplayName =
        activeWearable?.name?.takeIf { it.isNotBlank() }
            ?: wornEntry?.name?.takeIf { it.isNotBlank() }
            ?: selectedSlot.label
    val cardTitle =
        if (canModify) {
            stringResource(R.string.settings_outfits_appearance_editable_title, wearableDisplayName)
        } else {
            stringResource(R.string.settings_outfits_appearance_readonly_title, wearableDisplayName)
        }
    val subtitleText =
        when {
            savingWearable || isSyncActive -> {
                stringResource(R.string.settings_outfits_appearance_saving_wearable)
            }

            loadingWearable -> {
                stringResource(R.string.settings_outfits_appearance_loading_wearable)
            }

            errorMessage != null -> {
                errorMessage!!
            }

            isSlotDirty -> {
                stringResource(R.string.settings_outfits_appearance_unsaved_changes)
            }

            statusMessage != null -> {
                statusMessage!!
            }

            !canModify -> {
                stringResource(R.string.settings_outfits_appearance_no_modify_hint)
            }

            else -> {
                stringResource(R.string.settings_outfits_appearance_saved)
            }
        }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Horizontal Wearable Slot Chips
            item(key = "appearance_slot_chips") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier = Modifier.fillMaxWidth().testTag("appearance_slot_chips"),
                ) {
                    items(availableSlots, key = { it.code }) { slot ->
                        val isSelected = slot == selectedSlot
                        val chipHasDirty = editorState.hasDirtyLayerInSlot(slot)
                        val layerCount = wornWearables[slot].orEmpty().size
                        val slotTitle =
                            if (slot.allowsMultipleLayers && layerCount > 1) {
                                "${slot.label} ($layerCount)"
                            } else {
                                slot.label
                            }
                        Surface(
                            onClick = { selectedSlot = slot },
                            shape = LocalLinkpointLook.current.chipShape,
                            color = if (isSelected) cs.primaryContainer else cs.surfaceContainer,
                            contentColor = if (isSelected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            border = if (isSelected) null else BorderStroke(1.dp, cs.outlineVariant),
                            modifier =
                            Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("appearance_slot_${slot.name.lowercase()}"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = if (chipHasDirty) "$slotTitle •" else slotTitle,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            // 1b. Inline Stacked Layer Selector Chips (shown for multi-layer BoM/clothing slots)
            if (selectedSlot.allowsMultipleLayers && slotLayers.size > 1) {
                item(key = "appearance_layer_chips_${selectedSlot.code}") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_outfits_appearance_layers_header),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text =
                                pluralStringResource(
                                    R.plurals.settings_outfits_appearance_layers_active_count,
                                    slotLayers.size,
                                    slotLayers.size,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(horizontal = 2.dp),
                            modifier = Modifier.fillMaxWidth().testTag("appearance_layer_chips"),
                        ) {
                            itemsIndexed(slotLayers, key = { _, layer -> layer.itemId }) { index, layer ->
                                val isLayerSelected = layer.itemId == wornItemId
                                val isLayerDirty = editorState.isSlotDirty(selectedSlot, layer.itemId)
                                val layerName = layer.name.ifBlank { selectedSlot.label }
                                val chipLabel = "${index + 1}. $layerName"
                                ThemedChip(
                                    selected = isLayerSelected,
                                    onClick = {
                                        selectedLayerIds = selectedLayerIds + (selectedSlot to layer.itemId)
                                    },
                                    label = {
                                        Text(
                                            text = if (isLayerDirty) "$chipLabel •" else chipLabel,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    modifier =
                                    Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("appearance_layer_${selectedSlot.name.lowercase()}_$index"),
                                )
                            }
                        }
                    }
                }
            }

            // 2. Compact Action Card (Title, Unsaved Status, Discard, Save, Save As Copy)
            item(key = "appearance_action_card") {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainer,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth().testTag("appearance_action_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = cardTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitleText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color =
                                    when {
                                        errorMessage != null -> cs.error
                                        isSlotDirty -> cs.primary
                                        else -> cs.onSurfaceVariant
                                    },
                                    modifier = Modifier.linkpointPoliteStatus().testTag("appearance_status_text"),
                                )
                            }
                            ThemedButton(
                                enabled = isSlotDirty && !savingWearable && !isSyncActive,
                                variant = ThemedButtonVariant.TEXT,
                                onClick = { discardCurrentSlot() },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("appearance_discard"),
                            ) {
                                Text(stringResource(R.string.settings_outfits_appearance_discard))
                            }
                        }
                        if (wearableLoadFailed) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = cs.errorContainer.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth().testTag("appearance_load_error_banner"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = cs.error,
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_outfits_appearance_wearable_load_failed),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onErrorContainer,
                                        modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                                    )
                                    ThemedButton(
                                        onClick = { loadRetryNonce++ },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("appearance_load_retry_button"),
                                        variant = ThemedButtonVariant.TEXT,
                                    ) {
                                        Text(stringResource(R.string.settings_outfits_appearance_retry))
                                    }
                                }
                            }
                        }
                        val activeSyncError = errorMessage ?: (syncState as? AppearanceSyncState.Failed)?.message
                        val requiresSaveAsNew = (syncState as? AppearanceSyncState.Failed)?.requiresSaveAsNew == true
                        when {
                            syncState is AppearanceSyncState.Uploading || syncState is AppearanceSyncState.Baking -> {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.surfaceContainerLow,
                                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
                                    modifier = Modifier.fillMaxWidth().testTag("shape_sync_progress_banner"),
                                ) {
                                    Row(
                                        modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                            .linkpointPoliteStatus(
                                                if (syncState is AppearanceSyncState.Uploading) {
                                                    (syncState as AppearanceSyncState.Uploading).message
                                                } else {
                                                    (syncState as AppearanceSyncState.Baking).message
                                                },
                                                mergeDescendants = true,
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CrystalLoader(
                                            modifier = Modifier.size(16.dp),
                                            variant = CrystalLoaderVariant.Inline,
                                        )
                                        Text(
                                            text =
                                            if (syncState is AppearanceSyncState.Uploading) {
                                                stringResource(R.string.settings_outfits_appearance_shape_uploading)
                                            } else {
                                                stringResource(R.string.settings_outfits_appearance_shape_baking)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.primary,
                                        )
                                    }
                                }
                            }

                            activeSyncError != null -> {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.errorContainer.copy(alpha = 0.35f),
                                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.55f)),
                                    modifier = Modifier.fillMaxWidth().testTag("shape_sync_error_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.ErrorOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = cs.error,
                                        )
                                        Text(
                                            text = activeSyncError,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onErrorContainer,
                                            modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                                        )
                                        if (requiresSaveAsNew && selectedSlot == WearableType.SHAPE) {
                                            ThemedButton(
                                                onClick = { showSaveAsDialog = true },
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(
                                                        minHeight = 48.dp,
                                                    ).testTag("shape_error_save_as_new"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(
                                                    stringResource(
                                                        R.string.settings_outfits_appearance_save_as_new_shape,
                                                    ),
                                                )
                                            }
                                        } else {
                                            ThemedButton(
                                                onClick = {
                                                    if (selectedSlot == WearableType.SHAPE) {
                                                        launchShapeSync(saveAsNew = false)
                                                    } else {
                                                        executeRebakeAction(
                                                            isConnected = isConnected,
                                                            disconnectedError = disconnectedMessage,
                                                        ) { host.session.rebakeAvatarTextures() }?.let {
                                                            errorMessage =
                                                                it
                                                        }
                                                    }
                                                },
                                                modifier =
                                                Modifier
                                                    .defaultMinSize(
                                                        minHeight = 48.dp,
                                                    ).testTag("shape_sync_retry_button"),
                                                variant = ThemedButtonVariant.TEXT,
                                            ) {
                                                Text(stringResource(R.string.settings_outfits_appearance_retry))
                                            }
                                        }
                                    }
                                }
                            }

                            !isConnected -> {
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.errorContainer.copy(alpha = 0.25f),
                                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("shape_disconnected_banner"),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.ErrorOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = cs.error,
                                        )
                                        Text(
                                            text = disconnectedMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onErrorContainer,
                                            modifier = Modifier.weight(1f).linkpointPoliteStatus(),
                                        )
                                    }
                                }
                            }

                            syncState is AppearanceSyncState.Succeeded -> {
                                val succeeded = syncState as AppearanceSyncState.Succeeded
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = cs.surfaceContainerLow,
                                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth().testTag("shape_sync_success_banner"),
                                ) {
                                    Row(
                                        modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                            .linkpointPoliteStatus(succeeded.message, mergeDescendants = true),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.CloudDone,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = cs.primary,
                                        )
                                        Text(
                                            text = succeeded.message,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.primary,
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ThemedButton(
                                enabled = canSaveInPlace,
                                onClick = {
                                    val wearableToSave = activeWearable ?: return@ThemedButton
                                    savingWearable = true
                                    errorMessage = null
                                    statusMessage = null
                                    scope.launch {
                                        try {
                                            val outcome =
                                                executeWearableInPlaceSave(
                                                    isConnected = isConnected,
                                                    disconnectedError = disconnectedMessage,
                                                    clearSyncStatus = host.session::clearAppearanceSyncStatus,
                                                    currentSyncState = { host.session.appearanceSyncState.value },
                                                ) {
                                                    val _ =
                                                        host.session.saveWearableInPlace(
                                                            wearableType = selectedSlot,
                                                            wearable = wearableToSave,
                                                            visualParams = params,
                                                            itemId = wornItemId,
                                                        )
                                                }
                                            if (outcome.saved) {
                                                host.appearanceDraft.onWearableSaved(
                                                    slot = selectedSlot,
                                                    savedWearable = wearableToSave,
                                                    itemId = wornItemId,
                                                )
                                                statusMessage = "Saved $wearableDisplayName"
                                            } else {
                                                errorMessage = outcome.errorMessage ?: "Could not save wearable"
                                            }
                                        } finally {
                                            savingWearable = false
                                        }
                                    }
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("appearance_save"),
                            ) {
                                Text(stringResource(R.string.settings_outfits_appearance_save))
                            }
                            ThemedButton(
                                enabled =
                                !savingWearable && !isSyncActive && !loadingWearable &&
                                    (selectedSlot == WearableType.SHAPE || activeWearable != null),
                                variant =
                                if (!canModify && !loadingWearable && wornEntry != null) {
                                    ThemedButtonVariant.PRIMARY
                                } else {
                                    ThemedButtonVariant.OUTLINED
                                },
                                onClick = {
                                    if (selectedSlot == WearableType.SHAPE) {
                                        showSaveAsDialog = true
                                    } else {
                                        copyNameDraft = "$wearableDisplayName (Copy)".take(63)
                                        showSaveCopyDialog = true
                                    }
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag(
                                        if (selectedSlot ==
                                            WearableType.SHAPE
                                        ) {
                                            "shape_save_as_new"
                                        } else {
                                            "appearance_save_as_copy"
                                        },
                                    ),
                            ) {
                                Icon(
                                    Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text =
                                    if (selectedSlot == WearableType.SHAPE) {
                                        stringResource(R.string.settings_outfits_appearance_save_as_new_shape)
                                    } else {
                                        stringResource(R.string.settings_outfits_appearance_save_as_copy)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selectedSlot == WearableType.SHAPE) {
                            ThemedHudChip(
                                label = stringResource(R.string.settings_outfits_appearance_live_3d_preview),
                                icon = Icons.Filled.ViewInAr,
                                active = true,
                                onClick = {
                                    host.requestAppNavigation(
                                        tab = "WORLD",
                                        worldTool = "BODY_SHAPE",
                                        zenMode = false,
                                    )
                                },
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_open_live_preview"),
                            )
                        }
                    }
                }
            }

            // 3. Curated Parameter Sliders Grouped by Category (with search + category filter for 83 Shape params)
            if (selectedSlot == WearableType.SHAPE) {
                item(key = "shape_hover_height") {
                    ThemedToolPanel(
                        title = stringResource(R.string.appearance_grid_hover_title),
                        subtitle = stringResource(R.string.appearance_grid_hover_subtitle),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = LocaleFormatters.formatSignedMeters(hoverHeight),
                                style = MaterialTheme.typography.headlineSmall,
                                color = cs.primary,
                                modifier = Modifier.testTag("shape_hover_value"),
                            )
                            ThemedButton(
                                onClick = { host.setLocalHoverHeight(0f, syncImmediately = true) },
                                enabled = abs(hoverHeight) > 0.004f,
                                modifier =
                                Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_hover_reset"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(stringResource(R.string.world_quick_prefs_reset_0_00m))
                            }
                        }
                        ThemedLabeledSlider(
                            label = stringResource(R.string.appearance_grid_hover_title),
                            value = hoverHeight.coerceIn(-2.0f, 2.0f),
                            onValueChange = { next ->
                                val snapped = if (abs(next) < 0.015f) 0f else next
                                host.setLocalHoverHeight(snapped)
                            },
                            valueRange = -2.0f..2.0f,
                            unit = SliderValueUnit.METERS,
                            valueFormatter = { LocaleFormatters.formatSignedMeters(it) },
                            showHeader = false,
                            sliderModifier = Modifier.testTag("shape_hover_slider"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.appearance_grid_hover_min),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.appearance_grid_hover_max),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThemedButton(
                                onClick = {
                                    host.setLocalHoverHeight(hoverHeight - 0.01f, syncImmediately = true)
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_hover_minus"),
                                variant = ThemedButtonVariant.TONAL,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Remove,
                                    contentDescription = stringResource(R.string.hover_height_decrease_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.appearance_grid_hover_step_minus))
                            }
                            ThemedButton(
                                onClick = {
                                    host.setLocalHoverHeight(hoverHeight + 0.01f, syncImmediately = true)
                                },
                                modifier =
                                Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("shape_hover_plus"),
                                variant = ThemedButtonVariant.TONAL,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = stringResource(R.string.hover_height_increase_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.appearance_grid_hover_step_plus))
                            }
                        }
                    }
                }
                item(key = "shape_search_box") {
                    ThemedTextField(
                        value = shapeSearchQuery,
                        onValueChange = { shapeSearchQuery = it },
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .worldTextInputFocus(
                                host.worldInput,
                            ).testTag("appearance_shape_search"),
                        singleLine = true,
                        placeholder = {
                            Text(
                                pluralStringResource(
                                    R.plurals.settings_outfits_appearance_shape_search_placeholder,
                                    shapeSliderCount,
                                    shapeSliderCount,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon =
                        if (shapeSearchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { shapeSearchQuery = "" }) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription =
                                        stringResource(
                                            R.string.settings_outfits_appearance_shape_search_clear_cd,
                                        ),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                item(key = "shape_category_chips") {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().testTag("appearance_shape_category_row"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(shapeCategories, key = { it }) { category ->
                                val count = groupedSliders[category]?.size ?: 0
                                ThemedChip(
                                    selected = trimmedShapeQuery.isEmpty() && selectedShapeCategory == category,
                                    onClick = {
                                        selectedShapeCategory = category
                                        if (shapeSearchQuery.isNotEmpty()) shapeSearchQuery = ""
                                    },
                                    label = { Text("$category ($count)") },
                                    modifier = Modifier.testTag("appearance_shape_cat_chip_$category"),
                                )
                            }
                        }
                        Text(
                            text = stringResource(BodyShapeEditorLogic.sexFilterCaptionRes(isMale)),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.testTag("appearance_sex_filter_caption"),
                        )
                    }
                }
                item(key = "shape_cat_title") {
                    val heading =
                        if (trimmedShapeQuery.isNotEmpty()) {
                            "Matches (${visibleShapeSliders.size})"
                        } else {
                            "$selectedShapeCategory (${visibleShapeSliders.size})"
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThemedSectionTitle(heading)
                        ThemedButton(
                            onClick = {
                                val previousWearable = activeWearable
                                val previousParams = params.copyOf()
                                val wasSlotDirty = isSlotDirty
                                val neutralParams = VisualParams.defaultParams()
                                val neutralWearable =
                                    activeWearable?.let { base ->
                                        var updated = base
                                        for (spec in VisualParams.EDITABLE_SLIDERS) {
                                            updated = updated.withSliderNormalized(spec, spec.defaultNormalized)
                                        }
                                        updated
                                    }
                                applyPreview(neutralWearable, neutralParams)
                                statusMessage = "Reset local shape sliders"
                                val msg = ctx.getString(R.string.settings_outfits_reset_shape_undo)
                                val undoLabel = ctx.getString(R.string.shell_undo_action)
                                scope.launch {
                                    val _ = showUndoSnackbar(snack, msg, undoLabel) {
                                        val restored =
                                            host.appearanceDraft.restoreSlotSnapshot(
                                                slot = WearableType.SHAPE,
                                                previousWearable = previousWearable,
                                                previousParams = previousParams,
                                                wasSlotDirty = wasSlotDirty,
                                                itemId = wornItemId,
                                            )
                                        statusMessage = "Restored previous shape sliders"
                                        errorMessage = null
                                        applyShapePreviewToScene(host = host, selfId = selfId, nextParams = restored.params)
                                    }
                                }
                            },
                            variant = ThemedButtonVariant.OUTLINED,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("shape_reset_defaults"),
                        ) {
                            Text(stringResource(R.string.settings_outfits_appearance_reset_neutral))
                        }
                    }
                }
                if (visibleShapeSliders.isEmpty()) {
                    item(key = "shape_empty_search") {
                        Text(
                            text =
                            stringResource(
                                R.string.settings_outfits_appearance_shape_search_empty,
                                trimmedShapeQuery,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                } else {
                    item(key = "appearance_shape_group_${selectedShapeCategory}_$trimmedShapeQuery") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainer,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (spec in visibleShapeSliders) {
                                    val value =
                                        activeWearable?.readSliderNormalized(spec)
                                            ?: VisualParams.readSlider(params, spec)
                                    val isWearableHover = spec.id == VisualParams.PARAM_ID_HOVER
                                    val baseLabel =
                                        if (isWearableHover) {
                                            stringResource(R.string.appearance_wearable_shape_hover_label)
                                        } else {
                                            spec.label
                                        }
                                    ThemedLabeledSlider(
                                        label =
                                        if (trimmedShapeQuery.isNotEmpty()) {
                                            "$baseLabel (${spec.category})"
                                        } else {
                                            baseLabel
                                        },
                                        value = value,
                                        onValueChange = { nextVal ->
                                            val updatedWearable = activeWearable?.withSliderNormalized(spec, nextVal)
                                            val nextParams = VisualParams.writeSlider(params, spec, nextVal)
                                            applyPreview(updatedWearable, nextParams, editedSpec = spec)
                                        },
                                        valueRange = 0f..1f,
                                        unit = if (isWearableHover) SliderValueUnit.METERS else SliderValueUnit.PERCENT,
                                        valueFormatter =
                                        if (isWearableHover) {
                                            { normalized ->
                                                val meters = (-2.0f + normalized * 4.0f).let { if (abs(it) < 0.016f) 0f else it }
                                                AccessibleControlsDefaults.formatSignedMeters(meters)
                                            }
                                        } else {
                                            null
                                        },
                                        summary =
                                        if (isWearableHover) {
                                            stringResource(R.string.appearance_wearable_shape_hover_summary)
                                        } else {
                                            null
                                        },
                                        sliderModifier = Modifier.testTag("appearance_slider_${spec.id}"),
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                for ((category, sliders) in groupedSliders) {
                    item(key = "appearance_cat_${selectedSlot.code}_$category") {
                        ThemedSectionTitle(category)
                    }
                    item(key = "appearance_group_${selectedSlot.code}_$category") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = cs.surfaceContainer,
                            border = BorderStroke(1.dp, cs.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                for (spec in sliders) {
                                    val value =
                                        activeWearable?.readSliderNormalized(spec)
                                            ?: VisualParams.readSlider(params, spec)
                                    ThemedLabeledSlider(
                                        label = spec.label,
                                        value = value,
                                        onValueChange = { nextVal ->
                                            val updatedWearable = activeWearable?.withSliderNormalized(spec, nextVal)
                                            val nextParams = VisualParams.writeSlider(params, spec, nextVal)
                                            applyPreview(updatedWearable, nextParams, editedSpec = spec)
                                        },
                                        valueRange = 0f..1f,
                                        unit = SliderValueUnit.PERCENT,
                                        sliderModifier = Modifier.testTag("appearance_slider_${spec.id}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Wearable Texture Slots (Skin, Hair, Eyes, Clothing, Tattoo, Alpha, Universal)
            if (textureSlots.isNotEmpty()) {
                item(key = "appearance_tex_title_${selectedSlot.code}") {
                    ThemedSectionTitle(
                        stringResource(R.string.settings_outfits_appearance_textures_section, selectedSlot.label),
                    )
                }
                item(key = "appearance_tex_card_${selectedSlot.code}") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = cs.surfaceContainer,
                        border = BorderStroke(1.dp, cs.outlineVariant),
                        modifier = Modifier.fillMaxWidth().testTag("appearance_textures_card"),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            textureSlots.forEachIndexed { index, slotSpec ->
                                if (index > 0) {
                                    HorizontalDivider(color = cs.outlineVariant)
                                }
                                val currentTexId = activeWearable?.textures?.get(slotSpec.teIndex)
                                val hasTex = currentTexId != null && currentTexId != FaceAppearance.NULL_ID
                                val currentTexLabel =
                                    if (hasTex) {
                                        textureNameByAssetId[currentTexId] ?: currentTexId.toString().take(8)
                                    } else {
                                        "—"
                                    }
                                Row(
                                    modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 72.dp)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier =
                                        Modifier
                                            .size(48.dp)
                                            .background(
                                                if (hasTex) cs.surfaceContainerHigh else cs.surfaceContainerLow,
                                                MaterialTheme.shapes.extraSmall,
                                            ).border(1.dp, cs.outlineVariant, MaterialTheme.shapes.extraSmall),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Image,
                                            contentDescription = null,
                                            tint = if (hasTex) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = slotSpec.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = currentTexLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    ThemedButton(
                                        variant = ThemedButtonVariant.OUTLINED,
                                        enabled = activeWearable != null,
                                        onClick = {
                                            manualTextureUuid = if (hasTex) currentTexId.toString() else ""
                                            pickingTextureSlot = slotSpec
                                        },
                                        modifier =
                                        Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("appearance_pick_texture_${slotSpec.teIndex}"),
                                    ) {
                                        Text(stringResource(R.string.settings_outfits_appearance_pick))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hostSnack == null) {
            LinkpointSnackbarHost(
                hostState = fallbackSnack,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (showSaveAsDialog) {
        SaveShapeAsDialog(
            host = host,
            initialName = defaultNewShapeName,
            onDismiss = { showSaveAsDialog = false },
            onSave = { chosenName ->
                showSaveAsDialog = false
                launchShapeSync(saveAsNew = true, newName = chosenName)
            },
        )
    }

    if (showSaveCopyDialog) {
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_save_copy_dialog_title, selectedSlot.label),
            onDismissRequest = { showSaveCopyDialog = false },
            confirmButton = {
                ThemedButton(
                    enabled = !savingWearable && !isSyncActive && activeWearable != null,
                    onClick = {
                        val wearableToCopy = activeWearable ?: return@ThemedButton
                        val chosenName = copyNameDraft.trim().ifBlank { "$wearableDisplayName (Copy)" }
                        showSaveCopyDialog = false
                        savingWearable = true
                        errorMessage = null
                        statusMessage = null
                        scope.launch {
                            try {
                                val newWorn =
                                    host.session.saveWearableAsCopy(
                                        wearableType = selectedSlot,
                                        wearable = wearableToCopy,
                                        newName = chosenName,
                                        visualParams = params,
                                        itemId = wornItemId,
                                    )
                                val latestSync = host.session.appearanceSyncState.value
                                if (latestSync is AppearanceSyncState.Failed) {
                                    errorMessage = latestSync.message
                                } else {
                                    val savedCopy = wearableToCopy.copy(name = newWorn.name)
                                    selectedLayerIds = selectedLayerIds + (selectedSlot to newWorn.itemId)
                                    host.appearanceDraft.onWearableSaved(
                                        slot = selectedSlot,
                                        savedWearable = savedCopy,
                                        itemId = wornItemId,
                                        newItemId = newWorn.itemId,
                                    )
                                    statusMessage = "Saved and wearing \"${newWorn.name}\""
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                errorMessage = e.message ?: "Could not save wearable copy"
                            } finally {
                                savingWearable = false
                            }
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("appearance_confirm_save_copy"),
                ) {
                    Text(stringResource(R.string.settings_outfits_appearance_save_as_copy))
                }
            },
            dismissButton = {
                ThemedButton(
                    variant = ThemedButtonVariant.TEXT,
                    onClick = { showSaveCopyDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.settings_cache_settings_cancel))
                }
            },
        ) {
            ThemedTextField(
                value = copyNameDraft,
                onValueChange = { copyNameDraft = it.take(63) },
                label = { Text(stringResource(R.string.settings_outfits_appearance_wearable_name_label)) },
                singleLine = true,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("appearance_copy_name_input"),
            )
        }
    }

    val activeTextureSlot = pickingTextureSlot
    if (activeTextureSlot != null) {
        ThemedDialog(
            title = stringResource(R.string.settings_outfits_appearance_pick_texture_title, activeTextureSlot.label),
            onDismissRequest = { pickingTextureSlot = null },
            scrollableBody = false,
            confirmButton = {
                ThemedButton(
                    enabled = activeWearable != null && runCatching { UUID.fromString(manualTextureUuid) }.isSuccess,
                    onClick = {
                        val wearable = activeWearable ?: return@ThemedButton
                        val parsedUuid =
                            runCatching { UUID.fromString(manualTextureUuid) }.getOrNull() ?: return@ThemedButton
                        applyPreview(wearable.withTexture(activeTextureSlot.teIndex, parsedUuid), params)
                        pickingTextureSlot = null
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.settings_outfits_appearance_apply_uuid))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ThemedButton(
                        variant = ThemedButtonVariant.TEXT,
                        enabled = activeWearable != null,
                        onClick = {
                            val wearable = activeWearable ?: return@ThemedButton
                            applyPreview(
                                wearable.withTexture(activeTextureSlot.teIndex, FaceAppearance.NULL_ID),
                                params,
                            )
                            pickingTextureSlot = null
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_outfits_appearance_clear_texture))
                    }
                    ThemedButton(
                        variant = ThemedButtonVariant.TEXT,
                        onClick = { pickingTextureSlot = null },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_cache_settings_cancel))
                    }
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (inventoryTextures.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_outfits_appearance_no_inventory_textures),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(220.dp)) {
                        items(inventoryTextures, key = { it.id }) { texItem ->
                            SafeListItem(
                                headlineContent = {
                                    Text(
                                        texItem.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        texItem.assetId.toString().take(8),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                                modifier =
                                Modifier.clickable(role = Role.Button) {
                                    val chosenUuid = texItem.assetId ?: return@clickable
                                    val wearable = activeWearable ?: return@clickable
                                    applyPreview(
                                        wearable.withTexture(activeTextureSlot.teIndex, chosenUuid),
                                        params,
                                    )
                                    pickingTextureSlot = null
                                },
                            )
                        }
                    }
                }
                ThemedTextField(
                    value = manualTextureUuid,
                    onValueChange = { manualTextureUuid = it.trim() },
                    label = { Text(stringResource(R.string.settings_outfits_appearance_texture_uuid_label)) },
                    singleLine = true,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .worldTextInputFocus(host.worldInput)
                        .testTag("appearance_texture_uuid_input"),
                )
            }
        }
    }
}
