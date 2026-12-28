package app.linkpoint.core.model

import java.util.UUID

/**
 * Planned `@<type_code><layer_index>` COF/outfit link descriptions and ordered target item UUIDs
 * per stackable [WearableType] slot.
 */
data class WearableLayerOrderPlan(
    val descriptionsByTargetId: Map<UUID, String>,
    val orderedTargetIdsBySlot: Map<WearableType, List<UUID>>,
)

/**
 * Shared planner for Second Life stacked wearable layer ordering across outfit saves, in-place
 * outfit updates, wearable copy saves, folder wear, and Current Outfit Folder (COF) reconciliation.
 */
object WearableLayerOrderPlanner {
    private val NULL_UUID: UUID = UUID(0L, 0L)
    private const val ASSET_TYPE_LINK_FOLDER: Int = 25

    /**
     * Build desired `@<type_code><layer_index>` link descriptions and per-slot ordered target UUIDs
     * from [wornWearables] for all stackable [WearableType] slots.
     *
     * Non-stackable slots (body parts and Physics) are omitted because
     * [WearableLayerOrderCodec.format] returns `null` for them.
     */
    fun plan(wornWearables: Map<WearableType, List<WornWearable>>): WearableLayerOrderPlan {
        val descriptionsByTargetId = LinkedHashMap<UUID, String>()
        val orderedTargetIdsBySlot = LinkedHashMap<WearableType, List<UUID>>()
        for ((slot, layers) in wornWearables) {
            if (!slot.allowsMultipleLayers || layers.isEmpty()) continue
            val validTargetIds = ArrayList<UUID>(layers.size)
            for (worn in layers) {
                if (worn.itemId != NULL_UUID) {
                    validTargetIds += worn.itemId
                }
            }
            if (validTargetIds.isEmpty()) continue
            orderedTargetIdsBySlot[slot] = validTargetIds
            for ((layerIdx, targetId) in validTargetIds.withIndex()) {
                WearableLayerOrderCodec.format(slot, layerIdx)?.let { desc ->
                    descriptionsByTargetId[targetId] = desc
                }
            }
        }
        return WearableLayerOrderPlan(
            descriptionsByTargetId = descriptionsByTargetId,
            orderedTargetIdsBySlot = orderedTargetIdsBySlot,
        )
    }

    /**
     * Resolve the desired link description for an outfit or COF item.
     *
     * For stackable wearable slots, prefers the planned description in [desiredDescriptions],
     * falling back to a valid `@<type_code><layer_index>` token already present on
     * [cofLinkDescription], and finally [fallbackDescription].
     *
     * For non-stackable wearables (body parts, Physics) and non-wearable items, preserves
     * [fallbackDescription] unchanged.
     */
    fun resolveLinkDescription(
        slot: WearableType?,
        targetId: UUID,
        desiredDescriptions: Map<UUID, String>,
        cofLinkDescription: String? = null,
        fallbackDescription: String,
    ): String {
        if (slot == null || !slot.allowsMultipleLayers) return fallbackDescription
        desiredDescriptions[targetId]?.let { return it }
        cofLinkDescription
            ?.takeIf { WearableLayerOrderCodec.parseForSlot(it, slot) != null }
            ?.let { return it }
        return fallbackDescription
    }

    /**
     * Compute the post-replacement worn wearables map when replacing [replacedItemId] (or appending
     * when not found) with [newWorn] in [slot], preserving the replaced layer's exact stack index.
     */
    fun planReplacement(
        currentWearables: Map<WearableType, List<WornWearable>>,
        slot: WearableType,
        newWorn: WornWearable,
        replacedItemId: UUID?,
    ): Map<WearableType, List<WornWearable>> {
        val updated = LinkedHashMap<WearableType, List<WornWearable>>(currentWearables.size + 1)
        updated.putAll(currentWearables)
        val latestLayers = updated[slot].orEmpty()
        updated[slot] = if (!slot.allowsMultipleLayers || latestLayers.isEmpty()) {
            listOf(newWorn)
        } else if (replacedItemId != null && latestLayers.any { it.itemId == replacedItemId }) {
            latestLayers.map { if (it.itemId == replacedItemId) newWorn else it }
        } else {
            latestLayers.filterNot { it.itemId == newWorn.itemId } + newWorn
        }
        return updated
    }

    /**
     * Stably sort stackable slots in [wornWearables] against `@<type_code><layer_index>`
     * descriptions found in [cofItems], leaving non-stackable slots and entries without COF
     * ordering metadata in their relative order.
     */
    fun reconcileWithCof(
        wornWearables: Map<WearableType, List<WornWearable>>,
        cofItems: List<InventoryItem>,
        resolveTargetId: (InventoryItem) -> UUID,
    ): Map<WearableType, List<WornWearable>> {
        if (wornWearables.isEmpty() || cofItems.isEmpty()) return wornWearables
        val cofDescByTargetId = HashMap<UUID, String>(cofItems.size)
        for (entry in cofItems) {
            if (entry.assetType == ASSET_TYPE_LINK_FOLDER) continue
            val targetId = resolveTargetId(entry)
            if (targetId == NULL_UUID) continue
            val existing = cofDescByTargetId[targetId]
            if (existing == null || WearableLayerOrderCodec.parse(entry.description) != null) {
                cofDescByTargetId[targetId] = entry.description
            }
        }
        if (cofDescByTargetId.isEmpty()) return wornWearables

        var changed = false
        val reconciled = LinkedHashMap<WearableType, List<WornWearable>>(wornWearables.size)
        for ((slot, layers) in wornWearables) {
            if (!slot.allowsMultipleLayers || layers.size < 2) {
                reconciled[slot] = layers
            } else {
                val sorted = WearableLayerOrderCodec.sortBySlotOrder(
                    entries = layers,
                    slotOf = { slot },
                    descriptionOf = { worn -> cofDescByTargetId[worn.itemId].orEmpty() },
                )
                if (sorted != layers) changed = true
                reconciled[slot] = sorted
            }
        }
        return if (changed) reconciled else wornWearables
    }
}
