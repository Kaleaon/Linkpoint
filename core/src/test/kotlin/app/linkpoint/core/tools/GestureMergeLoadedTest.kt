package app.linkpoint.core.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.UUID

class GestureMergeLoadedTest {
    private fun gesture(itemId: UUID, assetId: UUID, loaded: Boolean = false) = ActiveGesture(
        itemId = itemId,
        assetId = assetId,
        name = "g-$itemId",
        loaded = loaded,
    )

    @Test
    fun matchingItemAndAssetReplacesEntry() {
        val item = UUID.randomUUID()
        val asset = UUID.randomUUID()
        val existing = listOf(gesture(item, asset))
        val loaded = gesture(item, asset, loaded = true)
        assertEquals(listOf(loaded), GestureEngine.mergeLoadedActiveGestures(existing, listOf(loaded)))
    }

    @Test
    fun replacedAssetIsNotOverwrittenByStaleLoad() {
        val item = UUID.randomUUID()
        val current = gesture(item, UUID.randomUUID())
        val staleLoad = gesture(item, UUID.randomUUID(), loaded = true)
        val existing = listOf(current)
        assertSame(existing, GestureEngine.mergeLoadedActiveGestures(existing, listOf(staleLoad)))
    }

    @Test
    fun deactivatedGestureIsNotResurrected() {
        val other = gesture(UUID.randomUUID(), UUID.randomUUID())
        val staleLoad = gesture(UUID.randomUUID(), UUID.randomUUID(), loaded = true)
        val existing = listOf(other)
        assertSame(existing, GestureEngine.mergeLoadedActiveGestures(existing, listOf(staleLoad)))
    }

    @Test
    fun batchMergesOnlyStillMatchingEntries() {
        val itemA = UUID.randomUUID()
        val assetA = UUID.randomUUID()
        val itemB = UUID.randomUUID()
        val currentB = gesture(itemB, UUID.randomUUID())
        val existing = listOf(gesture(itemA, assetA), currentB)
        val loadedA = gesture(itemA, assetA, loaded = true)
        val staleB = gesture(itemB, UUID.randomUUID(), loaded = true)
        assertEquals(
            listOf(loadedA, currentB),
            GestureEngine.mergeLoadedActiveGestures(existing, listOf(loadedA, staleB)),
        )
    }

    @Test
    fun emptyInputsReturnExistingList() {
        val existing = listOf(gesture(UUID.randomUUID(), UUID.randomUUID()))
        assertSame(existing, GestureEngine.mergeLoadedActiveGestures(existing, emptyList()))
        assertEquals(
            emptyList<ActiveGesture>(),
            GestureEngine.mergeLoadedActiveGestures(
                emptyList(),
                listOf(gesture(UUID.randomUUID(), UUID.randomUUID(), loaded = true)),
            ),
        )
    }
}
