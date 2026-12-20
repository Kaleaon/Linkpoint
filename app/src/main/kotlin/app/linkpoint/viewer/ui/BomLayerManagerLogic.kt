package app.linkpoint.viewer.ui

import androidx.annotation.StringRes
import app.linkpoint.core.model.AttachmentPoints
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.WearableCategory
import app.linkpoint.core.model.WearableLayerOrderCodec
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.scene.AvatarAppearanceResolver
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

enum class LayerManagerCategory(val label: String, @param:StringRes val labelRes: Int) {
    ALL("All", labelRes = R.string.enum_layer_manager_category_all),
    BOM("BoM Layers", labelRes = R.string.enum_layer_manager_category_bom),
    CLOTHING("Clothing", labelRes = R.string.enum_layer_manager_category_clothing),
    BODY_PARTS("Body Parts", labelRes = R.string.enum_layer_manager_category_body_parts),
    ATTACHMENTS("Attachments", labelRes = R.string.enum_layer_manager_category_attachments),
}

data class BomChannelDiagnostic(
    val spec: AvatarTextureSlots.BomChannelSpec,
    val isHiddenClassic: Boolean,
    val resolvedTextureId: UUID?,
    val contributingLayers: List<WornWearable>,
) {
    val hasBakedTexture: Boolean get() = resolvedTextureId != null
}

data class WearableSlotStack(
    val wearableType: WearableType,
    val layers: List<WornWearable>,
    val allowsStacking: Boolean,
    val targetBakeLabels: List<String>,
)

data class WornAttachmentSummary(
    val key: String,
    val detachItemId: UUID?,
    val name: String,
    val attachmentPoint: Int,
    val attachmentPointLabel: String,
    val isHud: Boolean,
    val bomChannelsBound: List<String>,
    val localId: Long? = null,
)

data class InventoryWardrobeCandidate(
    val item: InventoryItem,
    val targetItemId: UUID,
    val resolvedName: String,
    val folderBreadcrumb: String,
    val wearableType: WearableType?,
    val effectiveAssetType: Int,
    val isAlreadyWorn: Boolean,
) {
    val isAttachableObject: Boolean get() = wearableType == null && InventoryState.isAttachableAssetType(effectiveAssetType)
    val typeBadgeLabel: String
        get() = wearableType?.label ?: when (effectiveAssetType) {
            49 -> "Mesh"
            6 -> "Object"
            13 -> "Body Part"
            5 -> "Clothing"
            else -> "Item"
        }
}

/**
 * Pure presentation logic for the Outfit & Body-of-Mesh (BoM) multi-layer clothing manager.
 */
object BomLayerManagerLogic {

    private val DISPLAY_SLOT_ORDER: List<WearableType> = listOf(
        WearableType.TATTOO,
        WearableType.ALPHA,
        WearableType.UNIVERSAL,
        WearableType.JACKET,
        WearableType.SHIRT,
        WearableType.UNDERSHIRT,
        WearableType.PANTS,
        WearableType.UNDERPANTS,
        WearableType.SKIRT,
        WearableType.SOCKS,
        WearableType.SHOES,
        WearableType.GLOVES,
        WearableType.PHYSICS,
        WearableType.SHAPE,
        WearableType.SKIN,
        WearableType.HAIR,
        WearableType.EYES,
    )

    private val CHANNEL_SHORT_LABEL_BY_SLOT: Map<Int, String> =
        AvatarTextureSlots.BOM_CHANNELS.associate { it.bakedSlot to it.shortLabel }

    fun displaySlotOrder(): List<WearableType> = DISPLAY_SLOT_ORDER

    /**
     * Combine live ordered [liveMap] wearable lists and Current Outfit Folder wearable links
     * into a single normalized bottom-to-top wearable layer list.
     */
    fun mergeWornLayers(
        liveMap: Map<WearableType, List<WornWearable>>,
        cofItems: List<InventoryItem>,
        inv: InventoryState,
        resolveSlot: (InventoryItem, InventoryState) -> WearableType?,
        isWearable: (InventoryItem, InventoryState) -> Boolean,
    ): List<WornWearable> {
        val merged = ArrayList<WornWearable>(liveMap.values.sumOf { it.size } + cofItems.size)
        val seenKeys = HashSet<Pair<WearableType, UUID>>()

        for ((slot, layers) in liveMap.entries.sortedBy { it.key.code }) {
            for (worn in layers) {
                if (seenKeys.add(slot to worn.itemId)) {
                    val resolved = inv.findItem(worn.itemId)?.let { inv.resolveItem(it) }
                    val resolvedName = resolved?.name?.takeIf { it.isNotBlank() }
                        ?: worn.name.takeIf { it.isNotBlank() }
                        ?: slot.label
                    val _ = merged.add(worn.copy(wearableType = slot, name = resolvedName))
                }
            }
        }

        // Supplement with any COF wearable entries not yet reported by AgentWearablesUpdate,
        // respecting persisted Second Life `@<type_code><layer_index>` COF link descriptions.
        val knownItemIds = merged.mapTo(HashSet()) { it.itemId }
        val cofWearables = ArrayList<Pair<WearableType, InventoryItem>>()
        for (item in cofItems) {
            if (item.assetType == 25) continue
            if (!isWearable(item, inv)) continue
            val slot = resolveSlot(item, inv) ?: continue
            val targetId = inv.linkTargetId(item)
            if (targetId in knownItemIds || item.id in knownItemIds) continue
            val _ = cofWearables.add(slot to item)
        }
        val orderedCofWearables = WearableLayerOrderCodec.sortBySlotOrder(
            entries = cofWearables,
            slotOf = { it.first },
            descriptionOf = { it.second.description },
        )
        for ((slot, item) in orderedCofWearables) {
            val targetId = inv.linkTargetId(item)
            if (targetId in knownItemIds || item.id in knownItemIds) continue
            val resolved = inv.resolveItem(item)
            val resolvedName = resolved.name.ifBlank { item.name }.ifBlank { slot.label }
            if (seenKeys.add(slot to targetId)) {
                val _ = knownItemIds.add(targetId)
                val _ = merged.add(
                    WornWearable(
                        wearableType = slot,
                        itemId = targetId,
                        assetId = resolved.assetId ?: UUID(0L, 0L),
                        name = resolvedName,
                    ),
                )
            }
        }

        return merged
    }

    /** Compute diagnostics for all 11 official Second Life / OpenSim Bakes on Mesh channels. */
    fun buildBomDiagnostics(
        wornLayers: List<WornWearable>,
        appearanceState: AvatarAppearanceState?,
        avatarObjectTextures: TextureEntry?,
        selfAttachments: List<SimObject>,
        hiddenClassicSlotsOverride: Set<Int>? = null,
    ): List<BomChannelDiagnostic> {
        val hiddenClassicSlots = hiddenClassicSlotsOverride ?: AvatarAppearanceResolver.hiddenClassicSlots(selfAttachments)
        return AvatarTextureSlots.BOM_CHANNELS.map { spec ->
            val resolvedId = AvatarAppearanceResolver.bakedTextureFor(
                slot = spec.bakedSlot,
                state = appearanceState,
                avatarObjectTextures = avatarObjectTextures,
            )?.takeUnless { it == FaceAppearance.BLANK_ID || AvatarTextureSlots.isUnsetTexture(it) }
            val contributors = wornLayers.filter { spec.bakedSlot in AvatarTextureSlots.affectedBakedSlots(it.wearableType) }
            BomChannelDiagnostic(
                spec = spec,
                isHiddenClassic = spec.bakedSlot in hiddenClassicSlots,
                resolvedTextureId = resolvedId,
                contributingLayers = contributors,
            )
        }
    }

    /** Build grouped & filtered slot stacks from [wornLayers] in visual display order. */
    fun buildSlotStacks(
        wornLayers: List<WornWearable>,
        category: LayerManagerCategory,
        selectedBakedSlot: Int? = null,
    ): List<WearableSlotStack> {
        if (category == LayerManagerCategory.ATTACHMENTS) return emptyList()
        val bySlot = wornLayers.groupBy { it.wearableType }
        val result = ArrayList<WearableSlotStack>()
        for (slot in DISPLAY_SLOT_ORDER) {
            if (!matchesCategory(slot, category)) continue
            val layers = bySlot[slot].orEmpty()
            if (layers.isEmpty()) continue
            val affectedSlots = AvatarTextureSlots.affectedBakedSlots(slot)
            if (selectedBakedSlot != null && selectedBakedSlot !in affectedSlots) continue
            val _ = result.add(
                WearableSlotStack(
                    wearableType = slot,
                    layers = layers,
                    allowsStacking = slot.allowsMultipleLayers,
                    targetBakeLabels = affectedSlots.mapNotNull { CHANNEL_SHORT_LABEL_BY_SLOT[it] },
                ),
            )
        }
        return result
    }

    /** Return empty stackable/clothing slots matching the current filter so users can quickly add new BoM/clothing layers. */
    fun emptyQuickAddSlots(
        wornLayers: List<WornWearable>,
        category: LayerManagerCategory,
        selectedBakedSlot: Int? = null,
    ): List<WearableType> {
        if (category == LayerManagerCategory.ATTACHMENTS || category == LayerManagerCategory.BODY_PARTS) {
            return emptyList()
        }
        val occupied = wornLayers.mapTo(HashSet()) { it.wearableType }
        return DISPLAY_SLOT_ORDER.filter { slot ->
            !slot.isBodyPart &&
                slot !in occupied &&
                matchesCategory(slot, category) &&
                (selectedBakedSlot == null || selectedBakedSlot in AvatarTextureSlots.affectedBakedSlots(slot))
        }
    }

    /** Build summaries of worn object/mesh attachments and HUDs, tagging which BoM channels each linkset references. */
    fun buildAttachmentSummaries(
        cofItems: List<InventoryItem>,
        inv: InventoryState,
        sceneObjects: List<SimObject>,
        objectProperties: Map<UUID, ObjectPropertiesInfo>,
        selfLocalId: Long?,
        wornWearableItemIds: Set<UUID>,
        baseColorResolver: ((SimObject, Int) -> UUID?)? = null,
        hasPbrOverrides: ((SimObject) -> Boolean)? = null,
        wornAttachmentIds: Set<UUID> = emptySet(),
        resolveTrackedPointId: ((UUID) -> Int?)? = null,
        context: android.content.Context? = null,
    ): List<WornAttachmentSummary> {
        val sceneSummaries = ArrayList<WornAttachmentSummary>()
        val sceneByAttachItemId = HashMap<UUID, MutableList<WornAttachmentSummary>>()
        val sceneByLowerName = HashMap<String, MutableList<WornAttachmentSummary>>()

        if (selfLocalId != null) {
            val byLocalId = HashMap<Long, SimObject>(sceneObjects.size)
            val roots = ArrayList<SimObject>()
            for (obj in sceneObjects) {
                val _ = byLocalId.put(obj.localId, obj)
                if (obj.parentId == selfLocalId) {
                    val _ = roots.add(obj)
                }
            }
            val linksetByRootLocalId = HashMap<Long, MutableList<SimObject>>(roots.size)
            for (root in roots) {
                linksetByRootLocalId[root.localId] = mutableListOf(root)
            }
            for (obj in sceneObjects) {
                if (obj.parentId == selfLocalId) continue
                var curParent = obj.parentId
                var hops = 0
                while (curParent != 0L && hops < 16) {
                    val bucket = linksetByRootLocalId[curParent]
                    if (bucket != null) {
                        val _ = bucket.add(obj)
                        break
                    }
                    curParent = byLocalId[curParent]?.parentId ?: 0L
                    hops++
                }
            }

            for (obj in roots) {
                val linkset = linksetByRootLocalId[obj.localId] ?: listOf(obj)
                val boundChannelLabels = bomBoundLabelsForLinkset(
                    linkset = linkset,
                    baseColorResolver = baseColorResolver,
                    hasPbrOverrides = hasPbrOverrides,
                )
                val pt = obj.attachmentPoint
                val ptLabel = AttachmentPoints.nameOf(pt)
                val propName = obj.fullId?.let { objectProperties[it]?.name }?.takeIf { it.isNotBlank() }
                val attachId = obj.attachItemId
                val summary = WornAttachmentSummary(
                    key = "scene_${obj.localId}",
                    detachItemId = attachId,
                    name = propName
                        ?: context?.getString(app.linkpoint.viewer.R.string.world_attachment_point_fallback, ptLabel)
                        ?: "$ptLabel Attachment",
                    attachmentPoint = pt,
                    attachmentPointLabel = ptLabel,
                    isHud = AttachmentPoints.isHud(pt),
                    bomChannelsBound = boundChannelLabels,
                    localId = obj.localId,
                )
                val _ = sceneSummaries.add(summary)
                if (attachId != null) {
                    val _ = sceneByAttachItemId.getOrPut(attachId) { ArrayList() }.add(summary)
                } else if (propName != null) {
                    val _ = sceneByLowerName.getOrPut(propName.lowercase()) { ArrayList() }.add(summary)
                }
            }
        }

        val out = ArrayList<WornAttachmentSummary>()
        val matchedSceneKeys = HashSet<String>()
        val seenItemIds = HashSet<UUID>()

        fun matchSceneSummary(
            primaryId: UUID,
            secondaryId: UUID? = null,
            tertiaryId: UUID? = null,
            fallbackName: String? = null,
        ): WornAttachmentSummary? {
            val byPrimary = sceneByAttachItemId[primaryId]?.firstOrNull { it.key !in matchedSceneKeys }
            if (byPrimary != null) return byPrimary
            if (secondaryId != null && secondaryId != primaryId) {
                val bySecondary = sceneByAttachItemId[secondaryId]?.firstOrNull { it.key !in matchedSceneKeys }
                if (bySecondary != null) return bySecondary
            }
            if (tertiaryId != null && tertiaryId != primaryId && tertiaryId != secondaryId) {
                val byTertiary = sceneByAttachItemId[tertiaryId]?.firstOrNull { it.key !in matchedSceneKeys }
                if (byTertiary != null) return byTertiary
            }
            if (!fallbackName.isNullOrBlank()) {
                return sceneByLowerName[fallbackName.lowercase()]?.firstOrNull { it.key !in matchedSceneKeys }
            }
            return null
        }

        fun resolvePoint(
            matchedScene: WornAttachmentSummary?,
            primaryId: UUID,
            secondaryId: UUID? = null,
        ): Int = matchedScene?.attachmentPoint?.takeIf { it > 0 }
            ?: resolveTrackedPointId?.invoke(primaryId)?.takeIf { it > 0 }
            ?: if (secondaryId != null && secondaryId != primaryId) {
                resolveTrackedPointId?.invoke(secondaryId)?.takeIf { it > 0 }
            } else {
                null
            }
            ?: 0

        // 1. Current Outfit Folder attachments.
        for (item in cofItems) {
            if (!inv.isAttachableItem(item)) continue
            val targetId = inv.linkTargetId(item)
            if (item.id in wornWearableItemIds || targetId in wornWearableItemIds) continue
            if (item.id in seenItemIds || targetId in seenItemIds) continue
            val _ = seenItemIds.add(item.id)
            val _ = seenItemIds.add(targetId)
            val resolved = inv.resolveItem(item)
            val resolvedName = resolved.name.ifBlank { item.name }.ifBlank { "Attachment" }
            val matchedScene = matchSceneSummary(
                primaryId = targetId,
                secondaryId = item.id,
                fallbackName = resolvedName,
            )
            if (matchedScene != null) {
                val _ = matchedSceneKeys.add(matchedScene.key)
                matchedScene.detachItemId?.let { val _ = seenItemIds.add(it) }
            }
            val pt = resolvePoint(matchedScene = matchedScene, primaryId = targetId, secondaryId = item.id)
            val ptLabel = when {
                matchedScene != null && matchedScene.attachmentPoint > 0 -> matchedScene.attachmentPointLabel
                pt > 0 -> AttachmentPoints.nameOf(pt)
                matchedScene != null -> matchedScene.attachmentPointLabel
                else -> "Attached"
            }
            val isHud = if (pt > 0) AttachmentPoints.isHud(pt) else false
            val _ = out.add(
                WornAttachmentSummary(
                    key = "cof_${item.id}",
                    detachItemId = targetId,
                    name = resolvedName,
                    attachmentPoint = pt,
                    attachmentPointLabel = ptLabel,
                    isHud = isHud,
                    bomChannelsBound = matchedScene?.bomChannelsBound ?: emptyList(),
                    localId = matchedScene?.localId,
                ),
            )
        }

        // 2. Session-tracked attachments from wornAttachmentIds not already represented in COF.
        for (attachmentId in wornAttachmentIds) {
            if (attachmentId in wornWearableItemIds || attachmentId in seenItemIds) continue
            val raw = inv.findItem(attachmentId)
            val resolved = raw?.let { inv.resolveItem(it) }
            if (resolved != null) {
                val targetId = inv.linkTargetId(resolved)
                if (resolved.id in wornWearableItemIds ||
                    targetId in wornWearableItemIds ||
                    InventoryActionLogic.isWearable(inv, resolved) ||
                    inv.resolveWearableType(resolved) != null
                ) {
                    continue
                }
                if (resolved.id in seenItemIds || targetId in seenItemIds) continue
                val _ = seenItemIds.add(attachmentId)
                val _ = seenItemIds.add(resolved.id)
                val _ = seenItemIds.add(targetId)
                if (raw.id != resolved.id) {
                    val _ = seenItemIds.add(raw.id)
                }
                val baseName = resolved.name.ifBlank { raw.name }
                val matchedScene = matchSceneSummary(
                    primaryId = targetId,
                    secondaryId = attachmentId,
                    tertiaryId = resolved.id,
                    fallbackName = baseName.ifBlank { null },
                )
                if (matchedScene != null) {
                    val _ = matchedSceneKeys.add(matchedScene.key)
                    matchedScene.detachItemId?.let { val _ = seenItemIds.add(it) }
                }
                val pt = resolvePoint(matchedScene = matchedScene, primaryId = targetId, secondaryId = attachmentId)
                val ptLabel = when {
                    matchedScene != null && matchedScene.attachmentPoint > 0 -> matchedScene.attachmentPointLabel
                    pt > 0 -> AttachmentPoints.nameOf(pt)
                    matchedScene != null -> matchedScene.attachmentPointLabel
                    else -> "Attached"
                }
                val isHud = if (pt > 0) AttachmentPoints.isHud(pt) else false
                val displayName = baseName.ifBlank {
                    matchedScene?.name ?: if (pt > 0) "${AttachmentPoints.nameOf(pt)} Attachment" else "Attachment"
                }
                val _ = out.add(
                    WornAttachmentSummary(
                        key = "tracked_$targetId",
                        detachItemId = targetId,
                        name = displayName,
                        attachmentPoint = pt,
                        attachmentPointLabel = ptLabel,
                        isHud = isHud,
                        bomChannelsBound = matchedScene?.bomChannelsBound ?: emptyList(),
                        localId = matchedScene?.localId,
                    ),
                )
            } else {
                val _ = seenItemIds.add(attachmentId)
                val matchedScene = matchSceneSummary(primaryId = attachmentId)
                if (matchedScene != null) {
                    val _ = matchedSceneKeys.add(matchedScene.key)
                    matchedScene.detachItemId?.let { val _ = seenItemIds.add(it) }
                }
                val pt = resolvePoint(matchedScene = matchedScene, primaryId = attachmentId)
                val ptLabel = when {
                    matchedScene != null && matchedScene.attachmentPoint > 0 -> matchedScene.attachmentPointLabel
                    pt > 0 -> AttachmentPoints.nameOf(pt)
                    matchedScene != null -> matchedScene.attachmentPointLabel
                    else -> "Attached"
                }
                val isHud = if (pt > 0) AttachmentPoints.isHud(pt) else false
                val displayName = matchedScene?.name
                    ?: if (pt > 0) "${AttachmentPoints.nameOf(pt)} Attachment" else "Attachment"
                val _ = out.add(
                    WornAttachmentSummary(
                        key = "tracked_$attachmentId",
                        detachItemId = attachmentId,
                        name = displayName,
                        attachmentPoint = pt,
                        attachmentPointLabel = ptLabel,
                        isHud = isHud,
                        bomChannelsBound = matchedScene?.bomChannelsBound ?: emptyList(),
                        localId = matchedScene?.localId,
                    ),
                )
            }
        }

        // 3. Remaining live self-avatar scene objects not matched by COF or wornAttachmentIds.
        for (sceneSummary in sceneSummaries) {
            if (sceneSummary.key in matchedSceneKeys) continue
            val attachId = sceneSummary.detachItemId
            if (attachId != null && (attachId in seenItemIds || attachId in wornWearableItemIds)) continue
            val _ = out.add(sceneSummary)
        }
        return out
    }

    private fun bomBoundLabelsForLinkset(
        linkset: List<SimObject>,
        baseColorResolver: ((SimObject, Int) -> UUID?)?,
        hasPbrOverrides: ((SimObject) -> Boolean)?,
    ): List<String> = AvatarAppearanceResolver.hiddenClassicSlots(
        attachments = linkset,
        baseColorResolver = baseColorResolver,
        hasPbrOverrides = hasPbrOverrides,
    ).sorted().mapNotNull { CHANNEL_SHORT_LABEL_BY_SLOT[it] }

    /**
     * Collect wearable & attachable items from all loaded inventory folders (excluding Trash & Current Outfit),
     * filtered by optional [filterSlot], [category], and [query].
     */
    fun collectWardrobeCandidates(
        inv: InventoryState,
        wornWearableIds: Set<UUID>,
        attachedIds: Set<UUID>,
        filterSlot: WearableType? = null,
        category: LayerManagerCategory = LayerManagerCategory.ALL,
        query: String = "",
        locale: Locale = Locale.getDefault(),
    ): List<InventoryWardrobeCandidate> {
        val cofId = inv.currentOutfitFolderId()
        val normalizedQuery = query.trim()
        val seenTargets = HashSet<UUID>()
        val out = ArrayList<InventoryWardrobeCandidate>()

        for ((folderId, folderItems) in inv.items) {
            if (cofId != null && folderId == cofId) continue
            if (inv.isLibraryFolder(folderId)) continue
            val breadcrumb = inv.folderBreadcrumb(folderId)
            for (item in folderItems) {
                if (item.assetType == 25 || item.assetType == 8) continue
                if (inv.isItemInTrash(item)) continue
                if (inv.isLibraryItem(item)) continue
                val eff = inv.effectiveAssetType(item)
                val slot = resolveCandidateWearableSlot(item, inv, eff)
                if (slot == null && eff != 6 && eff != 49) continue
                if (filterSlot != null && slot != filterSlot) continue
                if (filterSlot == null && !matchesCandidateCategory(slot, eff, category)) continue

                val resolved = inv.resolveItem(item)
                if (inv.isLibraryItem(resolved)) continue
                if (inv.isItemOrTargetInTrash(item, resolved)) continue
                val resolvedName = resolved.name.ifBlank { item.name }.ifBlank { "Unnamed item" }
                if (normalizedQuery.isNotEmpty() &&
                    !resolvedName.contains(normalizedQuery, ignoreCase = true) &&
                    !breadcrumb.contains(normalizedQuery, ignoreCase = true) &&
                    !(slot?.label?.contains(normalizedQuery, ignoreCase = true) == true)
                ) {
                    continue
                }
                val targetId = inv.linkTargetId(item)
                if (!seenTargets.add(targetId)) continue
                val isWorn = targetId in wornWearableIds || item.id in wornWearableIds ||
                    targetId in attachedIds || item.id in attachedIds

                val _ = out.add(
                    InventoryWardrobeCandidate(
                        item = item,
                        targetItemId = targetId,
                        resolvedName = resolvedName,
                        folderBreadcrumb = breadcrumb,
                        wearableType = slot,
                        effectiveAssetType = eff,
                        isAlreadyWorn = isWorn,
                    ),
                )
            }
        }

        return out.sortedWith(
            compareBy<InventoryWardrobeCandidate> { if (it.isAlreadyWorn) 1 else 0 }
                .thenBy { it.wearableType?.code ?: 99 }
                .thenBy(LocaleFormatters.stringComparator(locale = locale)) { it.resolvedName }
                .thenBy { it.targetItemId },
        )
    }

    /** Runs [collectWardrobeCandidates] off the main thread on [dispatcher] (defaults to [Dispatchers.Default]). */
    suspend fun collectWardrobeCandidatesOffMainThread(
        inv: InventoryState,
        wornWearableIds: Set<UUID>,
        attachedIds: Set<UUID>,
        filterSlot: WearableType? = null,
        category: LayerManagerCategory = LayerManagerCategory.ALL,
        query: String = "",
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        locale: Locale = Locale.getDefault(),
    ): List<InventoryWardrobeCandidate> = withContext(dispatcher) {
        collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = wornWearableIds,
            attachedIds = attachedIds,
            filterSlot = filterSlot,
            category = category,
            query = query,
            locale = locale,
        )
    }

    /** Returns unloaded standard wardrobe folders (Clothing, Body Parts, My Outfits, Objects, Received Items, Current Outfit). */
    fun unloadedWardrobeFolderIds(inv: InventoryState): List<UUID> {
        val targets = listOf(5, 13, 48, 6, 46, 50)
        val ids = LinkedHashSet<UUID>()
        for (td in targets) {
            inv.personalSystemFolders(td).forEach { folder ->
                if (folder.id !in inv.loaded) {
                    val _ = ids.add(folder.id)
                }
            }
        }
        inv.folders.values.firstOrNull {
            it.name.equals("Received Items", ignoreCase = true) && !inv.isLibraryFolder(it.id)
        }?.let { rec ->
            if (rec.id !in inv.loaded) {
                val _ = ids.add(rec.id)
            }
        }
        return ids.toList()
    }

    fun layerOrderBadge(layerIndex: Int, totalInSlot: Int): String = when {
        totalInSlot <= 1 -> "Single"
        layerIndex == 0 -> "#1 Base"
        layerIndex == totalInSlot - 1 -> "#${layerIndex + 1} Top"
        else -> "#${layerIndex + 1}"
    }

    private fun resolveCandidateWearableSlot(
        item: InventoryItem,
        inv: InventoryState,
        effectiveAssetType: Int,
    ): WearableType? {
        inv.resolveWearableType(item)?.let { return it }
        val resolved = inv.resolveItem(item)
        if (resolved.assetType == 24) return null
        return when (effectiveAssetType) {
            13 -> WearableType.fromCode(resolved.flags and 0xFF)?.takeIf { it.isBodyPart } ?: WearableType.SHAPE
            5 -> WearableType.fromCode(resolved.flags and 0xFF)?.takeIf { !it.isBodyPart } ?: WearableType.SHIRT
            else -> null
        }
    }

    private fun matchesCategory(slot: WearableType, category: LayerManagerCategory): Boolean = when (category) {
        LayerManagerCategory.ALL -> true
        LayerManagerCategory.BOM -> slot.category == WearableCategory.BOM_COMPOSITE
        LayerManagerCategory.CLOTHING -> slot.category == WearableCategory.CLOTHING
        LayerManagerCategory.BODY_PARTS -> slot.category == WearableCategory.BODY_PART
        LayerManagerCategory.ATTACHMENTS -> false
    }

    private fun matchesCandidateCategory(
        slot: WearableType?,
        effectiveAssetType: Int,
        category: LayerManagerCategory,
    ): Boolean = when (category) {
        LayerManagerCategory.ALL -> true
        LayerManagerCategory.BOM -> slot?.isBomLayer == true
        LayerManagerCategory.CLOTHING -> slot != null && slot.category == WearableCategory.CLOTHING
        LayerManagerCategory.BODY_PARTS -> slot?.isBodyPart == true
        LayerManagerCategory.ATTACHMENTS -> slot == null && (effectiveAssetType == 6 || effectiveAssetType == 49)
    }
}
