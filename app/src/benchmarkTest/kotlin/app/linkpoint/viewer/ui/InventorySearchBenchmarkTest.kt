package app.linkpoint.viewer.ui

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.UUID

/**
 * Opt-in wall-clock microbenchmark for 50,000-item inventory search (word query, hex UUID query,
 * and InventoryTab.ALL filtering).
 * Run explicitly via `./gradlew :app:benchmarkTest`.
 */
class InventorySearchBenchmarkTest {

    private fun build50kInventory(): Pair<UUID, InventoryState> {
        val rootId = UUID(10L, 0L)
        val folderCount = 500
        val itemsPerFolder = 100
        val rng = Random(42L)
        val prefixes = arrayOf("Alpha", "beta", "Gamma", "delta", "Epsilon", "zeta", "Omega", "item")

        val folders = LinkedHashMap<UUID, InventoryFolder>(folderCount + 1)
        folders[rootId] = InventoryFolder(rootId, null, "My Inventory", 8, 1)
        val items = LinkedHashMap<UUID, List<InventoryItem>>(folderCount)
        val loaded = LinkedHashSet<UUID>(folderCount + 1)
        val _ = loaded.add(rootId)

        var seq = 0L
        for (f in 0 until folderCount) {
            val folderId = UUID(100L, f.toLong())
            folders[folderId] = InventoryFolder(folderId, rootId, "Folder-$f", -1, 1)
            val _ = loaded.add(folderId)
            val folderList = ArrayList<InventoryItem>(itemsPerFolder)
            for (i in 0 until itemsPerFolder) {
                val prefix = prefixes[rng.nextInt(prefixes.size)]
                val code = rng.nextInt(1_000_000)
                val name = "$prefix-${code.toString().padStart(6, '0')}-$seq"
                val _ = folderList.add(
                    InventoryItem(
                        id = UUID(200L, seq + 1L),
                        parentId = folderId,
                        name = name,
                        assetType = if (i % 5 == 0) InventoryActionLogic.ASSET_CLOTHING else InventoryActionLogic.ASSET_OBJECT,
                        invType = if (i % 5 == 0) 18 else InventoryActionLogic.ASSET_OBJECT,
                        description = if (seq == 25_000L) "unique target description" else "standard inventory item",
                        assetId = UUID(300L, seq + 1L),
                        creatorId = UUID(400L, (seq % 1000L) + 1L),
                        ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
                        creationDate = 1_700_000_000 + seq.toInt(),
                    ),
                )
                seq++
            }
            items[folderId] = folderList
        }

        val state = InventoryState(
            rootId = rootId,
            folders = folders,
            items = items,
            loaded = loaded,
        )
        return rootId to state
    }

    private fun measureTimingsNs(warmup: Int = 5, runs: Int = 9, block: () -> Int): Pair<LongArray, Int> {
        var lastCount = 0
        repeat(warmup) {
            lastCount = block()
        }
        val timingsNs = LongArray(runs)
        for (i in timingsNs.indices) {
            val startNs = System.nanoTime()
            lastCount = block()
            timingsNs[i] = System.nanoTime() - startNs
        }
        return timingsNs to lastCount
    }

    @Test
    fun benchmark50kInventorySearchWordHexAndAllTab() {
        val (rootId, state) = build50kInventory()
        val targetItemId = UUID(200L, 25_001L)
        val hexQuery = targetItemId.toString().substring(22)
        val allFilter = InventoryFilterState(
            tab = InventoryTab.ALL,
            assetFilter = InventoryAssetFilter.OBJECTS,
            permissionFilters = setOf(InventoryPermissionFilter.COPYABLE),
        )

        val (wordTimingsNs, wordCount) = measureTimingsNs {
            state.searchItems(query = "nonexistent-word-xyz").size
        }
        val (hexTimingsNs, hexCount) = measureTimingsNs {
            state.searchItems(query = hexQuery).size
        }
        val (allTabTimingsNs, allTabCount) = measureTimingsNs {
            InventoryActionLogic.resolveVisibleEntries(
                state = state,
                currentFolderId = rootId,
                query = "Alpha",
                filter = allFilter,
                sortOrder = InventorySortOrder.NAME_ASC,
            ).items.size
        }

        BenchmarkReporter.recordNanos(
            suite = "InventorySearchBenchmarkTest",
            metric = "word_query_50k",
            samplesNanos = wordTimingsNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "InventorySearchBenchmarkTest",
            metric = "hex_query_50k",
            samplesNanos = hexTimingsNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "InventorySearchBenchmarkTest",
            metric = "all_tab_filter_50k",
            samplesNanos = allTabTimingsNs,
            unit = "ms",
        )
        assertTrue("Expected zero hits for nonexistent word query", wordCount == 0)
        assertTrue("Expected at least one hit for hex query", hexCount >= 1)
        assertTrue("Expected hits for All tab query", allTabCount > 0)
    }
}
