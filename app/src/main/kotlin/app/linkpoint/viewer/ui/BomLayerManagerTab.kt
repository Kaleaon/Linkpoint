package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Dedicated **Outfit & Body-of-Mesh (BoM) Multi-Layer Clothing Manager**:
 * - 11-channel Bakes on Mesh composite inspector showing mesh-bound channels, classic body auto-hide,
 *   baked texture status, and ordered composite layer previews.
 * - Multi-layer wearable stacks per slot with Bottom-to-Top (`Move Up` / `Move Down`) priority
 *   reordering, per-layer removal, and quick slot clearing.
 * - Filterable Inventory Wardrobe Picker for stacking/replacing BoM layers, clothing, and mesh attachments.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BomLayerManagerTab(
    host: ViewerHost,
    modifier: Modifier = Modifier,
    onBackToOutfits: (() -> Unit)? = null,
) {
    val inv by host.session.inventory.collectAsState()
    val liveMap by host.session.wornWearables.collectAsState()
    val objectProps by host.session.objectProperties.collectAsState()
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val structuralRevision by host.session.scene.structuralRevision.collectAsState()
    val materialRevision by host.materials.completionRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    var categoryFilter by remember { mutableStateOf(LayerManagerCategory.ALL) }
    var selectedBakeSlot by remember { mutableStateOf<Int?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var pickerTargetSlot by remember { mutableStateOf<WearableType?>(null) }
    var pickerCategory by remember { mutableStateOf(LayerManagerCategory.ALL) }

    val cofId = host.session.currentOutfitFolderId()
    val cofItems = cofId?.let { inv.items[it] }.orEmpty()
    val selfId = host.session.selfId
    val meObj = remember(selfId, structuralRevision, appearanceRevision) {
        selfId?.let { host.session.scene.findByFullId(it) }
    }
    val selfAttachments = remember(meObj, structuralRevision, appearanceRevision) {
        meObj?.let { host.session.scene.bodyAttachmentsOf(it.localId) }.orEmpty()
    }
    val appearanceState = remember(selfId, appearanceRevision) {
        selfId?.let { host.session.scene.avatarAppearance(it) }
    }
    val hiddenClassicSlots = remember(selfAttachments, structuralRevision, materialRevision) {
        resolveBomHiddenClassicSlots(
            attachments = selfAttachments,
            scene = host.session.scene,
            materials = host.materials,
        )
    }

    val mergedLayers = remember(liveMap, cofItems, inv) {
        BomLayerManagerLogic.mergeWornLayers(
            liveMap = liveMap,
            cofItems = cofItems,
            inv = inv,
            resolveSlot = host.session::resolveWearableSlot,
            isWearable = host.session::isWearableItem,
        )
    }

    val bomDiagnostics = remember(mergedLayers, appearanceState, meObj, selfAttachments, hiddenClassicSlots) {
        BomLayerManagerLogic.buildBomDiagnostics(
            wornLayers = mergedLayers,
            appearanceState = appearanceState,
            avatarObjectTextures = meObj?.textures,
            selfAttachments = selfAttachments,
            hiddenClassicSlotsOverride = hiddenClassicSlots,
        )
    }

    val slotStacks = remember(mergedLayers, categoryFilter, selectedBakeSlot) {
        BomLayerManagerLogic.buildSlotStacks(
            wornLayers = mergedLayers,
            category = categoryFilter,
            selectedBakedSlot = selectedBakeSlot,
        )
    }

    val quickEmptySlots = remember(mergedLayers, categoryFilter, selectedBakeSlot) {
        BomLayerManagerLogic.emptyQuickAddSlots(
            wornLayers = mergedLayers,
            category = categoryFilter,
            selectedBakedSlot = selectedBakeSlot,
        )
    }

    val wornLayerIds = remember(mergedLayers) { mergedLayers.mapTo(HashSet()) { it.itemId } }
    val attachmentSummaries = remember(cofItems, inv, selfAttachments, objectProps, meObj, wornLayerIds) {
        BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = cofItems,
            inv = inv,
            sceneObjects = selfAttachments,
            objectProperties = objectProps,
            selfLocalId = meObj?.localId,
            wornWearableItemIds = wornLayerIds,
        )
    }
    val attachedTargetIds = remember(attachmentSummaries) {
        attachmentSummaries.mapNotNullTo(HashSet()) { it.detachItemId }
    }

    val bomLayerCount = remember(mergedLayers) { mergedLayers.count { it.wearableType.isBomLayer } }
    val activeBomChannelCount = remember(bomDiagnostics) { bomDiagnostics.count { it.isHiddenClassic } }
    val selectedChannelDiag = remember(bomDiagnostics, selectedBakeSlot) {
        selectedBakeSlot?.let { slot -> bomDiagnostics.firstOrNull { it.spec.bakedSlot == slot } }
    }

    fun openPicker(slot: WearableType?, category: LayerManagerCategory = categoryFilter) {
        pickerTargetSlot = slot
        pickerCategory = category
        pickerOpen = true
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "bom_manager_header") {
            ThemedToolPanel(
                title = "Multi-Layer & BoM Manager",
                subtitle = "${mergedLayers.size} layers ($bomLayerCount BoM) · $activeBomChannelCount/11 mesh-bound · ${attachmentSummaries.size} attachments",
                headerActions = {
                    if (onBackToOutfits != null) {
                        IconButton(
                            onClick = onBackToOutfits,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("bom_back_to_outfits_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Outfits", modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                refreshing = true
                                try {
                                    val _ = runCatching { host.session.requestAgentWearables() }
                                    if (cofId != null) {
                                        val err = executeInventoryFolderFetch("Could not refresh Current Outfit folder.") {
                                            host.session.fetchInventoryFolder(cofId)
                                        }
                                        status = err ?: "Synced wearables & Current Outfit"
                                    } else {
                                        status = "Requested simulator wearables update"
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } finally {
                                    refreshing = false
                                }
                            }
                        },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("bom_refresh_button"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh layers and BoM state", modifier = Modifier.size(18.dp))
                    }
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        onClick = { openPicker(slot = null, category = categoryFilter) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("bom_open_wardrobe_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Add Layer", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ThemedButton(
                        variant = ThemedButtonVariant.OUTLINED,
                        onClick = {
                            val _ = runCatching { host.session.rebakeAvatarTextures() }
                                .onSuccess { status = "Requested Bakes on Mesh texture rebake" }
                                .onFailure { status = it.message ?: "Rebake unavailable" }
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("bom_rebake_button"),
                    ) {
                        Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Rebake BoM", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (refreshing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.linkpointPoliteStatus("Syncing wearable layers…", mergeDescendants = true),
                    ) {
                        CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                        Text("Syncing wearable layers…", style = MaterialTheme.typography.labelMedium)
                    }
                }
                status?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.primary,
                        modifier = Modifier.linkpointPoliteStatus(),
                    )
                }
            }
        }

        item(key = "bom_channel_matrix") {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Layers, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.primary)
                            Column {
                                Text("Bakes on Mesh Channels (11)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Tap a channel to inspect its layer stack and filter slots",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        if (selectedBakeSlot != null) {
                            ThemedHudChip(
                                label = "Clear",
                                icon = Icons.Filled.Close,
                                onClick = { selectedBakeSlot = null },
                                modifier = Modifier.testTag("bom_clear_channel_filter"),
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (diag in bomDiagnostics) {
                            val slotCode = diag.spec.bakedSlot
                            val selected = selectedBakeSlot == slotCode
                            val layerCountLabel = if (diag.contributingLayers.isNotEmpty()) {
                                "${diag.spec.shortLabel} · ${diag.contributingLayers.size}"
                            } else {
                                diag.spec.shortLabel
                            }
                            ThemedHudChip(
                                label = layerCountLabel,
                                icon = if (diag.isHiddenClassic) Icons.Filled.VisibilityOff else null,
                                selected = selected,
                                active = selected || diag.isHiddenClassic,
                                accent = if (diag.hasBakedTexture) cs.primary else cs.secondary,
                                onClick = {
                                    selectedBakeSlot = if (selected) null else slotCode
                                },
                                modifier = Modifier.testTag("bom_channel_$slotCode"),
                            )
                        }
                    }

                    if (selectedChannelDiag != null) {
                        BomChannelInspectorCard(diag = selectedChannelDiag)
                    }
                }
            }
        }

        item(key = "bom_category_bar") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(LayerManagerCategory.entries, key = { it.name }) { cat ->
                    ThemedHudChip(
                        label = cat.label,
                        selected = categoryFilter == cat,
                        onClick = { categoryFilter = cat },
                        modifier = Modifier.testTag("bom_filter_${cat.name.lowercase()}"),
                    )
                }
            }
        }

        if (categoryFilter != LayerManagerCategory.ATTACHMENTS) {
            item(key = "sec_active_stacks") {
                val filterSuffix = selectedChannelDiag?.let { " · ${it.spec.label}" } ?: ""
                ThemedSectionTitle("Active Wearable Stacks (${slotStacks.sumOf { it.layers.size }})$filterSuffix")
            }

            if (slotStacks.isEmpty()) {
                item(key = "no_matching_stacks") {
                    Text(
                        text = if (selectedBakeSlot != null) {
                            "No worn layers composite onto ${selectedChannelDiag?.spec?.label ?: "this channel"}."
                        } else {
                            "No wearables worn in this category yet."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                items(slotStacks, key = { "stack_${it.wearableType.name}" }) { stack ->
                    WearableSlotStackCard(
                        stack = stack,
                        onAddLayer = { openPicker(slot = stack.wearableType) },
                        onClearSlot = {
                            val ok = runCatching { host.session.takeOffWearable(stack.wearableType) }.getOrDefault(false)
                            status = if (ok) "Cleared ${stack.wearableType.label}" else "Could not clear ${stack.wearableType.label}"
                        },
                        onMoveLayer = { itemId, delta ->
                            val ok = runCatching { host.session.moveWearableLayer(itemId, delta) }.getOrDefault(false)
                            status = if (ok) "Updated layer order for ${stack.wearableType.label}" else "Could not reorder layer"
                        },
                        onRemoveLayer = { layer ->
                            val ok = runCatching { host.session.takeOffWearableItem(layer.itemId) }.getOrDefault(false)
                            status = if (ok) {
                                "Took off ${layer.name.ifBlank { stack.wearableType.label }}"
                            } else {
                                "Cannot remove ${stack.wearableType.label}"
                            }
                        },
                    )
                }
            }

            if (quickEmptySlots.isNotEmpty()) {
                item(key = "quick_add_empty_slots") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemedSectionTitle("Add to Unoccupied Slot")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (slot in quickEmptySlots) {
                                ThemedHudChip(
                                    label = slot.label,
                                    icon = Icons.Filled.Add,
                                    onClick = { openPicker(slot = slot) },
                                    modifier = Modifier.testTag("bom_quick_slot_${slot.rlvaName}"),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (categoryFilter == LayerManagerCategory.ALL || categoryFilter == LayerManagerCategory.ATTACHMENTS) {
            item(key = "sec_mesh_attachments") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ThemedSectionTitle("Mesh & HUD Attachments (${attachmentSummaries.size})", modifier = Modifier.weight(1f))
                    ThemedHudChip(
                        label = "Attach Mesh",
                        icon = Icons.Filled.Add,
                        onClick = { openPicker(slot = null, category = LayerManagerCategory.ATTACHMENTS) },
                        modifier = Modifier.testTag("bom_add_attachment_button"),
                    )
                }
            }
            if (attachmentSummaries.isEmpty()) {
                item(key = "no_attachments") {
                    Text(
                        text = "No worn mesh bodies, heads, or HUD attachments detected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                items(attachmentSummaries, key = { it.key }) { att ->
                    AttachmentSummaryRow(
                        summary = att,
                        onDetach = {
                            val detachId = att.detachItemId ?: return@AttachmentSummaryRow
                            val ok = runCatching {
                                host.session.detachInventoryItem(detachId, att.attachmentPointLabel)
                            }.getOrDefault(false)
                            status = if (ok) "Detached ${att.name}" else "Blocked by RLVa"
                        },
                    )
                }
            }
        }
    }

    if (pickerOpen) {
        WardrobeLayerPickerSheet(
            host = host,
            initialSlot = pickerTargetSlot,
            initialCategory = pickerCategory,
            wornWearableIds = wornLayerIds,
            attachedIds = attachedTargetIds,
            onWearItem = { item, replaceSlot ->
                val ok = runCatching {
                    host.session.wearItem(item, replace = replaceSlot)
                }.getOrDefault(false)
                status = if (ok) {
                    if (replaceSlot) "Equipped ${item.name}" else "Added layer ${item.name}"
                } else {
                    "Could not equip ${item.name} (RLVa or disconnected)"
                }
                if (ok) pickerOpen = false
            },
            onDismiss = { pickerOpen = false },
        )
    }
}
