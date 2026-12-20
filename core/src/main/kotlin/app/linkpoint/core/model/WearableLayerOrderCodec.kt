package app.linkpoint.core.model

/**
 * Parsed Second Life Current Outfit Folder (COF) wearable layer ordering metadata.
 *
 * Second Life Server-Side Appearance (SSA) reads `@<type_code><layer_index>` descriptions on
 * stackable wearable `AT_LINK` items (e.g. `@400`, `@401` for Shirt layers 0 and 1; `@1400`,
 * `@1401` for Tattoo layers 0 and 1) to composite multi-layer wearables in deterministic
 * bottom-to-top order.
 */
data class WearableLayerOrder(
    val wearableType: WearableType,
    val layerIndex: Int,
)

/**
 * Shared codec for formatting and parsing Second Life `@<type_code><layer_index>` COF link
 * descriptions for stackable [WearableType] slots.
 */
object WearableLayerOrderCodec {
    const val ORDER_PREFIX: String = "@"
    const val MAX_LAYER_INDEX: Int = 99

    /**
     * Format a COF link description for [wearableType] at zero-based [layerIndex], or return `null`
     * for non-stackable slots (body parts, Physics) or out-of-range indices.
     */
    fun format(wearableType: WearableType, layerIndex: Int): String? {
        if (!wearableType.allowsMultipleLayers) return null
        if (layerIndex !in 0..MAX_LAYER_INDEX) return null
        return "$ORDER_PREFIX${wearableType.code}${layerIndex.toString().padStart(2, '0')}"
    }

    /**
     * Parse a Second Life `@<type_code><layer_index>` link description, returning `null` if
     * [description] does not match a valid wearable layer order token.
     */
    fun parse(description: String): WearableLayerOrder? {
        val trimmed = description.trim()
        if (!trimmed.startsWith(ORDER_PREFIX)) return null
        val digits = trimmed.substring(ORDER_PREFIX.length)
        if (digits.length < 3 || !digits.all { it in '0'..'9' }) return null
        val typeCode = digits.dropLast(2).toIntOrNull() ?: return null
        val layerIndex = digits.takeLast(2).toIntOrNull() ?: return null
        val wearableType = WearableType.fromCode(typeCode) ?: return null
        return WearableLayerOrder(wearableType = wearableType, layerIndex = layerIndex)
    }

    /**
     * Parse the zero-based layer index for [slot] from [description], returning `null` when
     * [description] is not a valid ordering token for [slot].
     */
    fun parseForSlot(description: String, slot: WearableType): Int? {
        if (!slot.allowsMultipleLayers) return null
        val parsed = parse(description) ?: return null
        return if (parsed.wearableType == slot) parsed.layerIndex else null
    }

    /**
     * Stably sort wearable entries within each stackable [WearableType] slot by their parsed
     * `@<type_code><layer_index>` link description while preserving relative order for entries
     * without ordering metadata and leaving non-stackable slots untouched.
     */
    fun <T> sortBySlotOrder(
        entries: List<T>,
        slotOf: (T) -> WearableType,
        descriptionOf: (T) -> String,
    ): List<T> {
        if (entries.size < 2) return entries
        val grouped = LinkedHashMap<WearableType, MutableList<T>>()
        for (entry in entries) {
            val _ = grouped.getOrPut(slotOf(entry)) { mutableListOf() }.add(entry)
        }
        val result = ArrayList<T>(entries.size)
        for ((slot, slotEntries) in grouped) {
            if (!slot.allowsMultipleLayers || slotEntries.size < 2) {
                val _ = result.addAll(slotEntries)
            } else {
                val sorted = slotEntries.sortedBy { entry ->
                    parseForSlot(descriptionOf(entry), slot) ?: Int.MAX_VALUE
                }
                val _ = result.addAll(sorted)
            }
        }
        return result
    }
}
