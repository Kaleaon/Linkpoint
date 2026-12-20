package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.ActiveGesture
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class GesturesManagerLogicTest {

    private fun invGesture(
        id: UUID = UUID.randomUUID(),
        name: String,
        description: String = "",
    ) = InventoryItem(
        id = id,
        parentId = UUID.randomUUID(),
        name = name,
        assetType = InventoryActionLogic.ASSET_GESTURE,
        invType = 20,
        description = description,
        assetId = UUID.randomUUID(),
    )

    private fun activeGesture(
        id: UUID = UUID.randomUUID(),
        name: String,
        trigger: String = "",
        replaceWith: String = "",
    ) = ActiveGesture(
        itemId = id,
        assetId = UUID.randomUUID(),
        name = name,
        trigger = trigger,
        replaceWith = replaceWith,
        loaded = true,
    )

    @Test
    fun filtersByNameTriggerAndReplacementCaseInsensitively() {
        val waveId = UUID.randomUUID()
        val cheerId = UUID.randomUUID()
        val bowId = UUID.randomUUID()

        val active = listOf(
            activeGesture(id = waveId, name = "Friendly Wave", trigger = "/wave", replaceWith = "waves warmly"),
            activeGesture(id = cheerId, name = "Victory Cheer", trigger = "/yay", replaceWith = "jumps for joy"),
        )
        val inventory = listOf(
            invGesture(id = waveId, name = "Friendly Wave"),
            invGesture(id = cheerId, name = "Victory Cheer"),
            invGesture(id = bowId, name = "Formal Bow", description = "Respectful greeting"),
        )
        val activeIds = setOf(waveId, cheerId)

        // Match by trigger
        val byTrigger = GesturesManagerLogic.filterAndSort(
            activeGestures = active,
            inventoryGestures = inventory,
            activeIds = activeIds,
            query = "/YAY",
            filterMode = GestureFilterMode.ALL,
            sortOrder = GestureSortOrder.A_TO_Z,
            locale = Locale.US,
        )
        assertEquals(listOf(cheerId), byTrigger.activeGestures.map { it.itemId })
        assertEquals(listOf(cheerId), byTrigger.inventoryGestures.map { it.id })

        // Match by replacement text
        val byReplacement = GesturesManagerLogic.filterAndSort(
            activeGestures = active,
            inventoryGestures = inventory,
            activeIds = activeIds,
            query = "warmly",
            filterMode = GestureFilterMode.ALL,
            sortOrder = GestureSortOrder.A_TO_Z,
            locale = Locale.US,
        )
        assertEquals(listOf(waveId), byReplacement.activeGestures.map { it.itemId })
        assertEquals(listOf(waveId), byReplacement.inventoryGestures.map { it.id })

        // Match by name / description on inactive inventory gesture
        val byName = GesturesManagerLogic.filterAndSort(
            activeGestures = active,
            inventoryGestures = inventory,
            activeIds = activeIds,
            query = "bow",
            filterMode = GestureFilterMode.ALL,
            sortOrder = GestureSortOrder.A_TO_Z,
            locale = Locale.US,
        )
        assertTrue(byName.activeGestures.isEmpty())
        assertEquals(listOf(bowId), byName.inventoryGestures.map { it.id })
    }

    @Test
    fun activeOnlyFilterHidesInventoryGesturesAndKeepsActiveMatches() {
        val activeId = UUID.randomUUID()
        val inactiveId = UUID.randomUUID()

        val result = GesturesManagerLogic.filterAndSort(
            activeGestures = listOf(activeGesture(id = activeId, name = "Dance Wave", trigger = "/wave")),
            inventoryGestures = listOf(
                invGesture(id = activeId, name = "Dance Wave"),
                invGesture(id = inactiveId, name = "Dance Clap"),
            ),
            activeIds = setOf(activeId),
            query = "dance",
            filterMode = GestureFilterMode.ACTIVE_ONLY,
            sortOrder = GestureSortOrder.A_TO_Z,
            locale = Locale.US,
        )

        assertEquals(listOf(activeId), result.activeGestures.map { it.itemId })
        assertTrue(result.inventoryGestures.isEmpty())
        assertEquals(setOf(activeId), result.visibleIds)
    }

    @Test
    fun sortOrdersSupportAToZAndActiveFirst() {
        val zActiveId = UUID.randomUUID()
        val aInactiveId = UUID.randomUUID()
        val mActiveId = UUID.randomUUID()

        val inventory = listOf(
            invGesture(id = zActiveId, name = "Zebra Dance"),
            invGesture(id = aInactiveId, name = "Apple Clap"),
            invGesture(id = mActiveId, name = "Mango Spin"),
        )
        val activeIds = setOf(zActiveId, mActiveId)

        val az = GesturesManagerLogic.filterAndSort(
            activeGestures = emptyList(),
            inventoryGestures = inventory,
            activeIds = activeIds,
            query = "",
            filterMode = GestureFilterMode.ALL,
            sortOrder = GestureSortOrder.A_TO_Z,
            locale = Locale.US,
        )
        assertEquals(listOf("Apple Clap", "Mango Spin", "Zebra Dance"), az.inventoryGestures.map { it.name })

        val activeFirst = GesturesManagerLogic.filterAndSort(
            activeGestures = emptyList(),
            inventoryGestures = inventory,
            activeIds = activeIds,
            query = "",
            filterMode = GestureFilterMode.ALL,
            sortOrder = GestureSortOrder.ACTIVE_FIRST,
            locale = Locale.US,
        )
        assertEquals(listOf("Mango Spin", "Zebra Dance", "Apple Clap"), activeFirst.inventoryGestures.map { it.name })
    }

    @Test
    fun filterAndSortOffMainThreadExecutesOnSuppliedDispatcher() = runBlocking {
        val workerThreadName = AtomicReference<String>("")
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread({
                workerThreadName.set(Thread.currentThread().name)
                runnable.run()
            }, "gestures-filter-worker")
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val id = UUID.randomUUID()
            val result = GesturesManagerLogic.filterAndSortOffMainThread(
                activeGestures = listOf(activeGesture(id = id, name = "Wave", trigger = "/wave")),
                inventoryGestures = listOf(invGesture(id = id, name = "Wave")),
                activeIds = setOf(id),
                query = "wave",
                filterMode = GestureFilterMode.ALL,
                sortOrder = GestureSortOrder.A_TO_Z,
                locale = Locale.US,
                dispatcher = dispatcher,
            )
            assertEquals("gestures-filter-worker", workerThreadName.get())
            assertEquals(listOf(id), result.activeGestures.map { it.itemId })
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun bulkSelectionHelpersToggleSelectAllAndResolveItems() {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()
        val visible = setOf(id1, id2)

        val selectedAll = GesturesManagerLogic.toggleSelectAllVisible(setOf(id1), visible)
        assertEquals(setOf(id1, id2), selectedAll)

        val deselectedAll = GesturesManagerLogic.toggleSelectAllVisible(setOf(id1, id2, id3), visible)
        assertEquals(setOf(id3), deselectedAll)

        val item1 = invGesture(id = id1, name = "One")
        val item2 = invGesture(id = id2, name = "Two")
        val resolved = GesturesManagerLogic.resolveItemsForBatchActivation(
            selectedIds = setOf(id1, id2, id3),
            inventoryGestures = listOf(item1),
            fallbackLookup = { if (it == id2) item2 else null },
        )
        assertEquals(setOf(id1, id2), resolved.map { it.id }.toSet())
    }
}
