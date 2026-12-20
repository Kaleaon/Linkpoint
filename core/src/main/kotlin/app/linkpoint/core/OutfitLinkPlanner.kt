package app.linkpoint.core

import app.linkpoint.core.inventory.AisLinkRequest
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableLayerOrderCodec
import app.linkpoint.core.model.WearableLayerOrderPlanner
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.ActiveGesture
import java.util.UUID

/**
 * Planned link creation entries and wearable layer descriptions for persisting the resident's
 * currently worn appearance into a new or existing outfit folder.
 */
data class OutfitLinkPlan(
    val desiredLinksByTarget: Map<UUID, AisLinkRequest>,
    val desiredWearableDescriptions: Map<UUID, String>,
    val skippedBrokenLinkCount: Int,
) {
    val linkRequests: List<AisLinkRequest>
        get() = desiredLinksByTarget.values.toList()
}

/**
 * Shared validated outfit link planner used by both save-new-outfit and in-place outfit update
 * flows. Resolves COF entries with [InventoryState.validatedLinkTargetId] and filters out
 * `NULL_UUID`, null `assetId`, cyclic `AT_LINK` chains, and [confirmedMissingItemIds] without
 * blocking on network fetches for valid unloaded targets. Also reconciles COF gesture links
 * against [activeGestures], omitting inactive or library gesture links and appending active
 * non-library gestures that lack a COF link.
 */
object OutfitLinkPlanner {
    private const val ASSET_TYPE_LINK: Int = 24
    private const val ASSET_TYPE_LINK_FOLDER: Int = 25
    private const val ASSET_TYPE_CLOTHING: Int = 5
    private const val ASSET_TYPE_BODYPART: Int = 13
    private const val ASSET_TYPE_GESTURE: Int = 21
    private const val INV_TYPE_WEARABLE: Int = 18
    private const val INV_TYPE_GESTURE: Int = 20

    fun plan(
        inventory: InventoryState,
        cofId: UUID?,
        wornWearables: Map<WearableType, List<WornWearable>>,
        confirmedMissingItemIds: Set<UUID>,
        activeGestures: List<ActiveGesture> = emptyList(),
        resolveWearableSlot: (InventoryItem, InventoryState) -> WearableType?,
    ): OutfitLinkPlan {
        val wornItems = if (cofId != null) inventory.items[cofId].orEmpty() else emptyList()
        val wearableOrderDescByTargetId = WearableLayerOrderPlanner.plan(wornWearables).descriptionsByTargetId
        val activeGestureIds = HashSet<UUID>(activeGestures.size * 2)
        for (gesture in activeGestures) {
            if (gesture.itemId != Messages.NULL_UUID) {
                activeGestureIds += gesture.itemId
                inventory.findItem(gesture.itemId)?.let { item ->
                    val resolvedTargetId = inventory.validatedLinkTargetId(item)
                    if (resolvedTargetId != null) {
                        activeGestureIds += resolvedTargetId
                    }
                }
            }
        }
        val desiredLinksByTarget = LinkedHashMap<UUID, AisLinkRequest>(
            wornItems.size + wornWearables.size + activeGestures.size,
        )
        val desiredWearableDescriptions = HashMap<UUID, String>()
        var skippedBrokenLinkCount = 0

        for (item in wornItems) {
            if (item.assetType == ASSET_TYPE_LINK_FOLDER) continue
            val targetId = inventory.validatedLinkTargetId(item)
            if (targetId == null || targetId in confirmedMissingItemIds) {
                skippedBrokenLinkCount++
                continue
            }
            val resolved = inventory.resolveItem(item)
            val effType = inventory.effectiveAssetType(item)
            if (effType == ASSET_TYPE_GESTURE &&
                ((targetId !in activeGestureIds && item.id !in activeGestureIds) || inventory.isLibraryItem(resolved))
            ) {
                continue
            }
            if (targetId in desiredLinksByTarget) continue
            val linkInvType = when (effType) {
                ASSET_TYPE_CLOTHING, ASSET_TYPE_BODYPART -> INV_TYPE_WEARABLE
                ASSET_TYPE_GESTURE -> INV_TYPE_GESTURE
                else -> resolved.invType
            }
            val wearableSlot = resolveWearableSlot(item, inventory)
            val linkDescription = WearableLayerOrderPlanner.resolveLinkDescription(
                slot = wearableSlot,
                targetId = targetId,
                desiredDescriptions = wearableOrderDescByTargetId,
                cofLinkDescription = item.description,
                fallbackDescription = resolved.description,
            )
            if (wearableSlot != null &&
                wearableSlot.allowsMultipleLayers &&
                WearableLayerOrderCodec.parseForSlot(linkDescription, wearableSlot) != null
            ) {
                desiredWearableDescriptions[targetId] = linkDescription
            }
            desiredLinksByTarget[targetId] = AisLinkRequest(
                targetId = targetId.toString(),
                assetType = ASSET_TYPE_LINK,
                invType = linkInvType,
                name = resolved.name.ifBlank { item.name },
                description = linkDescription,
            )
        }

        for ((slot, layers) in wornWearables.entries.sortedBy { it.key.code }) {
            for (worn in layers) {
                if (worn.itemId == Messages.NULL_UUID || worn.itemId in confirmedMissingItemIds) continue
                if (worn.itemId in desiredLinksByTarget) continue
                val resolved = inventory.findItem(worn.itemId)
                val label = worn.name.ifBlank { resolved?.name ?: slot.label }
                val linkDescription = WearableLayerOrderPlanner.resolveLinkDescription(
                    slot = slot,
                    targetId = worn.itemId,
                    desiredDescriptions = wearableOrderDescByTargetId,
                    fallbackDescription = resolved?.description ?: "",
                )
                if (slot.allowsMultipleLayers &&
                    WearableLayerOrderCodec.parseForSlot(linkDescription, slot) != null
                ) {
                    desiredWearableDescriptions[worn.itemId] = linkDescription
                }
                desiredLinksByTarget[worn.itemId] = AisLinkRequest(
                    targetId = worn.itemId.toString(),
                    assetType = ASSET_TYPE_LINK,
                    invType = INV_TYPE_WEARABLE,
                    name = label,
                    description = linkDescription,
                )
            }
        }

        for (gesture in activeGestures) {
            if (gesture.itemId == Messages.NULL_UUID) continue
            val invItem = inventory.findItem(gesture.itemId)
            val resolved = invItem?.let { inventory.resolveItem(it) }
            if (resolved != null && inventory.isLibraryItem(resolved)) continue
            val targetId = if (invItem != null) {
                inventory.validatedLinkTargetId(invItem) ?: continue
            } else {
                gesture.itemId
            }
            if (targetId == Messages.NULL_UUID ||
                targetId in confirmedMissingItemIds ||
                targetId in desiredLinksByTarget
            ) {
                continue
            }
            val label = resolved?.name?.ifBlank { gesture.name }?.ifBlank { "Gesture" }
                ?: gesture.name.ifBlank { "Gesture" }
            desiredLinksByTarget[targetId] = AisLinkRequest(
                targetId = targetId.toString(),
                assetType = ASSET_TYPE_LINK,
                invType = INV_TYPE_GESTURE,
                name = label,
                description = resolved?.description ?: "",
            )
        }

        return OutfitLinkPlan(
            desiredLinksByTarget = desiredLinksByTarget,
            desiredWearableDescriptions = desiredWearableDescriptions,
            skippedBrokenLinkCount = skippedBrokenLinkCount,
        )
    }
}
