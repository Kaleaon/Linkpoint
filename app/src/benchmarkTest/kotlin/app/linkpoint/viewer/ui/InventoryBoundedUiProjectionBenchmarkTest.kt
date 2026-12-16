package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.UUID

/**
 * Opt-in wall-clock microbenchmark for bounded top-K attachable inventory projection at 50k items.
 * Run explicitly via `./gradlew :app:benchmarkTest`.
 */
class InventoryBoundedUiProjectionBenchmarkTest {

    @Test
    fun selectTopAttachableItemsBenchmarkAt50kItemsUnder5MsAndMatchesFullSort() {
        val folderCount = 500
        val itemsPerFolder = 100
        val totalItems = folderCount * itemsPerFolder
        val rng = Random(42L)
        val prefixes = arrayOf("Alpha", "beta", "Gamma", "delta", "Epsilon", "zeta", "Omega", "item")

        val items = LinkedHashMap<UUID, List<InventoryItem>>(folderCount)
        var seq = 0L
        for (f in 0 until folderCount) {
            val folderId = UUID(100L, f.toLong())
            val folderList = ArrayList<InventoryItem>(itemsPerFolder)
            for (i in 0 until itemsPerFolder) {
                val prefix = prefixes[rng.nextInt(prefixes.size)]
                val code = rng.nextInt(1_000_000)
                val name = "$prefix-${code.toString().padStart(6, '0')}-$seq"
                val _ = folderList.add(
                    InventoryItem(
                        id = UUID(200L, seq),
                        parentId = folderId,
                        name = name,
                        assetType = InventoryActionLogic.ASSET_OBJECT,
                        invType = InventoryActionLogic.ASSET_OBJECT,
                        description = "",
                        assetId = UUID(20L, seq),
                    ),
                )
                seq++
            }
            items[folderId] = folderList
        }
        assertEquals(totalItems, seq.toInt())

        val expectedTop100 = items.values
            .flatten()
            .sortedWith(Comparator { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) })
            .take(100)

        var actualTop100: List<InventoryItem> = emptyList()
        repeat(8) {
            actualTop100 = InventoryActionLogic.selectTopAttachableItems(items, limit = 100)
        }
        assertEquals(expectedTop100, actualTop100)

        val timingsNs = LongArray(7)
        for (run in timingsNs.indices) {
            val startNs = System.nanoTime()
            val result = InventoryActionLogic.selectTopAttachableItems(items, limit = 100)
            timingsNs[run] = System.nanoTime() - startNs
            assertEquals(100, result.size)
        }
        timingsNs.sort()
        val medianMs = timingsNs[timingsNs.size / 2] / 1_000_000.0
        assertTrue(
            "Expected selectTopAttachableItems at 50k items to run in < 5.0 ms, measured median ${"%.2f".format(medianMs)} ms",
            medianMs < 5.0,
        )
    }
}
