package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.ActiveGesture
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale
import java.util.UUID

/** Filter mode for the Gestures Manager list. */
enum class GestureFilterMode {
    ALL,
    ACTIVE_ONLY,
}

/** Sort order for the Gestures Manager list. */
enum class GestureSortOrder {
    A_TO_Z,
    ACTIVE_FIRST,
}

/** Filtered and sorted gesture sections produced off the main thread. */
data class FilteredGesturesResult(
    val activeGestures: List<ActiveGesture> = emptyList(),
    val inventoryGestures: List<InventoryItem> = emptyList(),
) {
    /** Ordered unique IDs of all currently visible gestures (active section first, then inventory). */
    val visibleIds: Set<UUID>
        get() {
            val ids = LinkedHashSet<UUID>(activeGestures.size + inventoryGestures.size)
            for (gesture in activeGestures) {
                val _ = ids.add(gesture.itemId)
            }
            for (item in inventoryGestures) {
                val _ = ids.add(item.id)
            }
            return ids
        }
}

/**
 * Pure-Kotlin filtering, sorting, and bulk-selection logic for [GesturesScreen].
 *
 * Runs all search normalization and locale-aware sorting off the main thread via [Dispatchers.Default]
 * (injectable for deterministic unit tests).
 */
internal object GesturesManagerLogic {

    suspend fun filterAndSortOffMainThread(
        activeGestures: List<ActiveGesture>,
        inventoryGestures: List<InventoryItem>,
        activeIds: Set<UUID>,
        query: String,
        filterMode: GestureFilterMode,
        sortOrder: GestureSortOrder,
        locale: Locale = Locale.getDefault(),
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): FilteredGesturesResult = withContext(dispatcher) {
        filterAndSort(
            activeGestures = activeGestures,
            inventoryGestures = inventoryGestures,
            activeIds = activeIds,
            query = query,
            filterMode = filterMode,
            sortOrder = sortOrder,
            locale = locale,
        )
    }

    internal fun filterAndSort(
        activeGestures: List<ActiveGesture>,
        inventoryGestures: List<InventoryItem>,
        activeIds: Set<UUID>,
        query: String,
        filterMode: GestureFilterMode,
        sortOrder: GestureSortOrder,
        locale: Locale = Locale.getDefault(),
    ): FilteredGesturesResult {
        val needle = query.trim().lowercase(locale)
        val activeById = activeGestures.associateBy { it.itemId }
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }

        val filteredActive = activeGestures
            .filter { gesture -> matchesActiveGesture(gesture, needle, locale) }
            .sortedWith { a, b ->
                val aName = activeSortKey(a)
                val bName = activeSortKey(b)
                val cmp = collator.compare(aName, bName)
                if (cmp != 0) cmp else a.itemId.compareTo(b.itemId)
            }

        val filteredInventory = if (filterMode == GestureFilterMode.ACTIVE_ONLY) {
            emptyList()
        } else {
            inventoryGestures
                .filter { item -> matchesInventoryGesture(item, activeById[item.id], needle, locale) }
                .sortedWith { a, b ->
                    if (sortOrder == GestureSortOrder.ACTIVE_FIRST) {
                        val aActive = a.id in activeIds
                        val bActive = b.id in activeIds
                        if (aActive != bActive) {
                            return@sortedWith if (aActive) -1 else 1
                        }
                    }
                    val cmp = collator.compare(a.name, b.name)
                    if (cmp != 0) cmp else a.id.compareTo(b.id)
                }
        }

        return FilteredGesturesResult(
            activeGestures = filteredActive,
            inventoryGestures = filteredInventory,
        )
    }

    private fun activeSortKey(gesture: ActiveGesture): String = gesture.name.ifBlank { gesture.trigger.ifBlank { gesture.itemId.toString() } }

    private fun matchesActiveGesture(
        gesture: ActiveGesture,
        needle: String,
        locale: Locale,
    ): Boolean {
        if (needle.isEmpty()) return true
        return gesture.name.lowercase(locale).contains(needle) ||
            gesture.trigger.lowercase(locale).contains(needle) ||
            gesture.replaceWith.lowercase(locale).contains(needle)
    }

    private fun matchesInventoryGesture(
        item: InventoryItem,
        activeMatch: ActiveGesture?,
        needle: String,
        locale: Locale,
    ): Boolean {
        if (needle.isEmpty()) return true
        if (item.name.lowercase(locale).contains(needle)) return true
        if (item.description.lowercase(locale).contains(needle)) return true
        if (activeMatch != null) {
            if (activeMatch.trigger.lowercase(locale).contains(needle)) return true
            if (activeMatch.replaceWith.lowercase(locale).contains(needle)) return true
        }
        return false
    }

    /**
     * Resolves [selectedIds] to unique [InventoryItem] entries suitable for
     * `ViewerSession.activateGesturesBatch`. Items not found in [inventoryGestures]
     * are looked up via [fallbackLookup].
     */
    fun resolveItemsForBatchActivation(
        selectedIds: Set<UUID>,
        inventoryGestures: List<InventoryItem>,
        fallbackLookup: (UUID) -> InventoryItem?,
    ): List<InventoryItem> {
        if (selectedIds.isEmpty()) return emptyList()
        val byId = inventoryGestures.associateBy { it.id }
        val resolved = ArrayList<InventoryItem>(selectedIds.size)
        for (id in selectedIds) {
            val item = byId[id] ?: fallbackLookup(id) ?: continue
            val _ = resolved.add(item)
        }
        return resolved
    }

    /**
     * Toggles "Select all visible" / "Deselect all visible" against [visibleIds].
     * If every visible ID is already selected, removes all [visibleIds] from [selectedIds];
     * otherwise adds all [visibleIds].
     */
    fun toggleSelectAllVisible(
        selectedIds: Set<UUID>,
        visibleIds: Set<UUID>,
    ): Set<UUID> {
        if (visibleIds.isEmpty()) return selectedIds
        val allVisibleSelected = visibleIds.all { it in selectedIds }
        return if (allVisibleSelected) {
            selectedIds - visibleIds
        } else {
            selectedIds + visibleIds
        }
    }
}
