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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedIconButton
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
    val wornAttachmentIds by host.session.wornAttachmentIds.collectAsState()
    val objectProps by host.session.objectProperties.collectAsState()
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val activeOutfitOperationFolderId by host.session.activeOutfitOperationFolderId.collectAsState()
    val isSessionOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val isOutfitMutationBusy = isSessionOutfitMutationBusy || activeOutfitOperationFolderId != null
    val canMutateOutfit = isConnected && !isOutfitMutationBusy
    val syncState by host.session.appearanceSyncState.collectAsState()
    val isSyncActive = syncState.isActive
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val structuralRevision by host.session.scene.structuralRevision.collectAsState()
    val materialRevision by host.materials.completionRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme

    var categoryFilter by remember { mutableStateOf(LayerManagerCategory.ALL) }
    var selectedBakeSlot by remember { mutableStateOf<Int?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var pickerTargetSlot by remember { mutableStateOf<WearableType?>(null) }
    var pickerCategory by remember { mutableStateOf(LayerManagerCategory.ALL) }

    LaunchedEffect(host.session) {
        host.session.notices.collect { notice ->
            if (notice is ViewerNotice.Error) {
                status = notice.text
                statusIsError = true
            }
        }
    }

    val cofId = host.session.currentOutfitFolderId()
    val cofLoaded = cofId != null && cofId in inv.loaded
    LaunchedEffect(cofId, cofLoaded) {
        if (cofId != null && !cofLoaded) {
            refreshing = true
            try {
                val err = executeInventoryFolderFetch(context.getString(R.string.bom_layer_error_refresh_cof)) {
                    host.session.fetchInventoryFolder(cofId)
                }
                if (err != null) {
                    statusIsError = true
                    status = err
                }
            } finally {
                refreshing = false
            }
        }
    }
    val cofItems = cofId?.let { inv.items[it] }.orEmpty()
    val selfId = host.session.selfId
    val meObj = remember(selfId, structuralRevision, appearanceRevision) {
        selfId?.let { host.session.scene.findByFullId(it) }
    }
    val selfAttachments = remember(meObj, structuralRevision, appearanceRevision) {
        meObj?.let { host.session.scene.bodyAttachmentsOf(it.localId) }.orEmpty()
    }
    val wornHuds = remember(meObj, structuralRevision, appearanceRevision) {
        meObj?.let { host.session.scene.wornHudCandidates(it.localId) }.orEmpty()
    }
    val allSelfAttachments = remember(selfAttachments, wornHuds) {
        selfAttachments + wornHuds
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
    val attachmentSummaries = remember(
        cofItems,
        inv,
        allSelfAttachments,
        objectProps,
        meObj,
        wornLayerIds,
        wornAttachmentIds,
        structuralRevision,
        materialRevision,
    ) {
        BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = cofItems,
            inv = inv,
            sceneObjects = allSelfAttachments,
            objectProperties = objectProps,
            selfLocalId = meObj?.localId,
            wornWearableItemIds = wornLayerIds,
            baseColorResolver = { obj, faceIndex ->
                val matOverride = host.session.scene.overridesFor(obj.localId)?.get(faceIndex)
                matOverride?.textures?.getOrNull(TextureSlot.BASE_COLOR.ordinal)
                    ?: obj.materialIds.getOrNull(faceIndex)
                        ?.takeUnless { it == FaceAppearance.NULL_ID }
                        ?.let { id -> host.materials.peek(id)?.textures?.get(TextureSlot.BASE_COLOR) }
            },
            hasPbrOverrides = { obj -> !host.session.scene.overridesFor(obj.localId).isNullOrEmpty() },
            wornAttachmentIds = wornAttachmentIds,
            resolveTrackedPointId = host.session::resolveAttachmentPointId,
        )
    }
    val attachedTargetIds = remember(attachmentSummaries, wornAttachmentIds) {
        buildSet {
            val _ = addAll(wornAttachmentIds)
            for (summary in attachmentSummaries) {
                summary.detachItemId?.let { val _ = add(it) }
            }
        }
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
                title = stringResource(R.string.bom_layer_manager_title),
                subtitle = stringResource(
                    R.string.bom_layer_manager_subtitle,
                    pluralStringResource(R.plurals.bom_layer_count, mergedLayers.size, mergedLayers.size),
                    bomLayerCount,
                    activeBomChannelCount,
                    pluralStringResource(
                        R.plurals.bom_layer_attachment_count,
                        attachmentSummaries.size,
                        attachmentSummaries.size,
                    ),
                ),
                headerActions = {
                    if (onBackToOutfits != null) {
                        ThemedIconButton(
                            onClick = onBackToOutfits,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).testTag("bom_back_to_outfits_button"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.bom_layer_back_to_outfits_cd),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    ThemedIconButton(
                        onClick = {
                            scope.launch {
                                refreshing = true
                                try {
                                    val _ = runCatching { host.session.requestAgentWearables() }
                                    if (cofId != null) {
                                        val err = executeInventoryFolderFetch(context.getString(R.string.bom_layer_error_refresh_cof)) {
                                            host.session.fetchInventoryFolder(cofId)
                                        }
                                        statusIsError = err != null
                                        status = err ?: context.getString(R.string.bom_layer_status_synced_cof)
                                    } else {
                                        statusIsError = false
                                        status = context.getString(R.string.bom_layer_status_requested_wearables)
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
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.bom_layer_refresh_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemedButton(
                        enabled = canMutateOutfit,
                        onClick = { openPicker(slot = null, category = categoryFilter) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("bom_open_wardrobe_button"),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.bom_layer_add_layer), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ThemedButton(
                        variant = ThemedButtonVariant.OUTLINED,
                        enabled = canMutateOutfit && !isSyncActive,
                        onClick = {
                            status = null
                            statusIsError = false
                            val _ = runCatching { host.session.rebakeAvatarTextures() }
                                .onFailure {
                                    statusIsError = true
                                    status = it.message ?: context.getString(R.string.bom_layer_error_rebake_unavailable)
                                }
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).testTag("bom_rebake_button"),
                    ) {
                        if (isSyncActive) {
                            CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                            Spacer(Modifier.size(6.dp))
                            Text(
                                stringResource(R.string.settings_outfit_bom_dialogs_rebaking),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.bom_layer_rebake_bom), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (refreshing) {
                    val syncingWearablesText = stringResource(R.string.bom_layer_syncing_wearables)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.linkpointPoliteStatus(syncingWearablesText, mergeDescendants = true),
                    ) {
                        CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                        Text(syncingWearablesText, style = MaterialTheme.typography.labelMedium)
                    }
                }
                when (val st = syncState) {
                    is AppearanceSyncState.Idle -> Unit

                    is AppearanceSyncState.Uploading, is AppearanceSyncState.Baking -> {
                        val localizedMessage = st.formatLocalized()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.linkpointPoliteStatus(localizedMessage, mergeDescendants = true),
                        ) {
                            CrystalLoader(modifier = Modifier.size(16.dp), variant = CrystalLoaderVariant.Inline)
                            Text(localizedMessage, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                        }
                    }

                    is AppearanceSyncState.Succeeded -> {
                        Text(
                            text = st.formatLocalized(),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }

                    is AppearanceSyncState.Failed -> {
                        Text(
                            text = st.formatLocalized(),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.error,
                            modifier = Modifier.linkpointPoliteStatus(),
                        )
                    }
                }
                status?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (statusIsError) cs.error else cs.primary,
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
                                Text(stringResource(R.string.bom_layer_channels_title), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    stringResource(R.string.bom_layer_channels_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                        if (selectedBakeSlot != null) {
                            ThemedHudChip(
                                label = stringResource(R.string.bom_layer_clear_filter),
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
                        label = stringResource(
                            when (cat) {
                                LayerManagerCategory.ALL -> R.string.bom_layer_cat_all
                                LayerManagerCategory.BOM -> R.string.bom_layer_cat_bom
                                LayerManagerCategory.CLOTHING -> R.string.bom_layer_cat_clothing
                                LayerManagerCategory.BODY_PARTS -> R.string.bom_layer_cat_body_parts
                                LayerManagerCategory.ATTACHMENTS -> R.string.bom_layer_cat_attachments
                            },
                        ),
                        selected = categoryFilter == cat,
                        onClick = { categoryFilter = cat },
                        modifier = Modifier.testTag("bom_filter_${cat.name.lowercase()}"),
                    )
                }
            }
        }

        if (categoryFilter != LayerManagerCategory.ATTACHMENTS) {
            item(key = "sec_active_stacks") {
                val totalLayers = slotStacks.sumOf { it.layers.size }
                ThemedSectionTitle(
                    selectedChannelDiag?.let {
                        stringResource(R.string.bom_layer_active_stacks_filtered, totalLayers, it.spec.label)
                    } ?: stringResource(R.string.bom_layer_active_stacks, totalLayers),
                )
            }

            if (slotStacks.isEmpty()) {
                item(key = "no_matching_stacks") {
                    Text(
                        text = if (selectedBakeSlot != null) {
                            stringResource(
                                R.string.bom_layer_empty_channel_stacks,
                                selectedChannelDiag?.spec?.label ?: stringResource(R.string.bom_layer_this_channel),
                            )
                        } else {
                            stringResource(R.string.bom_layer_empty_category_stacks)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                items(slotStacks, key = { "stack_${it.wearableType.name}" }) { stack ->
                    WearableSlotStackCard(
                        stack = stack,
                        actionsEnabled = canMutateOutfit,
                        onAddLayer = { openPicker(slot = stack.wearableType) },
                        onClearSlot = {
                            val result = runCatching { host.session.takeOffWearableResult(stack.wearableType) }
                                .getOrElse {
                                    OutfitActionResult.Failed(
                                        it.message ?: context.getString(R.string.bom_layer_error_clear_slot, context.getString(stack.wearableType.labelRes())),
                                    )
                                }
                            statusIsError = !result.isSuccess
                            status = InventoryActionLogic.formatOutfitActionResult(context, result) {
                                context.getString(R.string.bom_layer_status_cleared_slot, context.getString(stack.wearableType.labelRes()))
                            }
                        },
                        onMoveLayer = { itemId, delta ->
                            val result = runCatching { host.session.moveWearableLayerResult(itemId, delta) }
                                .getOrElse {
                                    OutfitActionResult.Failed(
                                        it.message ?: context.getString(R.string.bom_layer_error_reorder),
                                    )
                                }
                            statusIsError = !result.isSuccess
                            status = InventoryActionLogic.formatOutfitActionResult(context, result) {
                                context.getString(R.string.bom_layer_status_reordered, context.getString(stack.wearableType.labelRes()))
                            }
                        },
                        onRemoveLayer = { layer ->
                            val result = runCatching { host.session.takeOffWearableItemResult(layer.itemId) }
                                .getOrElse {
                                    OutfitActionResult.Failed(
                                        it.message ?: context.getString(R.string.bom_layer_error_remove, context.getString(stack.wearableType.labelRes())),
                                    )
                                }
                            statusIsError = !result.isSuccess
                            status = InventoryActionLogic.formatOutfitActionResult(context, result) {
                                context.getString(R.string.bom_layer_status_took_off, layer.name.ifBlank { context.getString(stack.wearableType.labelRes()) })
                            }
                        },
                    )
                }
            }

            if (quickEmptySlots.isNotEmpty()) {
                item(key = "quick_add_empty_slots") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemedSectionTitle(stringResource(R.string.bom_layer_add_unoccupied_slot))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (slot in quickEmptySlots) {
                                ThemedHudChip(
                                    label = stringResource(slot.labelRes()),
                                    icon = Icons.Filled.Add,
                                    enabled = canMutateOutfit,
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
                    ThemedSectionTitle(
                        stringResource(R.string.bom_layer_mesh_attachments_title, attachmentSummaries.size),
                        modifier = Modifier.weight(1f),
                    )
                    ThemedHudChip(
                        label = stringResource(R.string.bom_layer_attach_mesh),
                        icon = Icons.Filled.Add,
                        enabled = canMutateOutfit,
                        onClick = { openPicker(slot = null, category = LayerManagerCategory.ATTACHMENTS) },
                        modifier = Modifier.testTag("bom_add_attachment_button"),
                    )
                }
            }
            if (attachmentSummaries.isEmpty()) {
                item(key = "no_attachments") {
                    Text(
                        text = stringResource(R.string.bom_layer_no_attachments),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            } else {
                items(attachmentSummaries, key = { it.key }) { att ->
                    AttachmentSummaryRow(
                        summary = att,
                        detachEnabled = canMutateOutfit,
                        onDetach = {
                            val detachId = att.detachItemId
                            val localId = att.localId
                            if (detachId == null && localId == null) return@AttachmentSummaryRow
                            val pointName = if (att.attachmentPoint != 0) att.attachmentPointLabel else ""
                            val result = runCatching {
                                when {
                                    detachId != null -> host.session.detachInventoryItemResult(detachId, pointName)
                                    localId != null -> host.session.detachWornObjectResult(localId, pointName)
                                    else -> return@AttachmentSummaryRow
                                }
                            }.getOrElse {
                                OutfitActionResult.Failed(
                                    it.message ?: context.getString(R.string.bom_layer_error_detach, att.name),
                                )
                            }
                            statusIsError = !result.isSuccess
                            status = InventoryActionLogic.formatOutfitActionResult(context, result) {
                                context.getString(R.string.bom_layer_status_detached, att.name)
                            }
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
            wearEnabled = canMutateOutfit,
            onWearItem = { item, replaceSlot ->
                if (!canMutateOutfit) return@WardrobeLayerPickerSheet
                val result = runCatching {
                    host.session.wearItemResult(item, replace = replaceSlot)
                }.getOrElse {
                    OutfitActionResult.Failed(
                        it.message ?: context.getString(R.string.bom_layer_error_equip, item.name),
                    )
                }
                statusIsError = !result.isSuccess
                status = InventoryActionLogic.formatOutfitActionResult(context, result) {
                    if (replaceSlot) {
                        context.getString(R.string.bom_layer_status_equipped, item.name)
                    } else {
                        context.getString(R.string.bom_layer_status_added_layer, item.name)
                    }
                }
                if (result.isSuccess) pickerOpen = false
            },
            onDismiss = { pickerOpen = false },
        )
    }
}
