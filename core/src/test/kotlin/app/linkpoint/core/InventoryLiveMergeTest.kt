package app.linkpoint.core

import app.linkpoint.core.model.InventoryDeliveryEvent
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class InventoryLiveMergeTest {

    private fun noopHttp(): Http = object : Http {
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(404, ByteArray(0))
    }

    private fun makeItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID,
        name: String,
        crc32: Long = 0L,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = 6,
        invType = 6,
        description = "",
        assetId = UUID.randomUUID(),
        crc32 = crc32,
    )

    @Test
    fun crossFolderMovesAndCaseInsensitiveSortAndDeliveryEvent() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(noopHttp(), scope)
        try {
            val folderA = UUID.randomUUID()
            val folderB = UUID.randomUUID()
            val folderC = UUID.randomUUID()
            val movedItemId = UUID.randomUUID()

            val deliveries = CopyOnWriteArrayList<InventoryDeliveryEvent>()
            val collectorJob = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                session.inventoryDeliveries.collect { deliveries += it }
            }

            session.mergeLiveInventoryUpdate(
                folders = listOf(
                    InventoryFolder(folderA, Messages.NULL_UUID, "Folder A", -1, 1),
                    InventoryFolder(folderB, Messages.NULL_UUID, "Folder B", -1, 1),
                    InventoryFolder(folderC, Messages.NULL_UUID, "Folder C", -1, 1),
                ),
                items = listOf(
                    makeItem(parentId = folderA, name = "zeta", crc32 = 101L),
                    makeItem(id = movedItemId, parentId = folderA, name = "middle", crc32 = 102L),
                    makeItem(parentId = folderA, name = "Alpha", crc32 = 103L),
                    makeItem(parentId = folderB, name = "delta", crc32 = 201L),
                    makeItem(parentId = folderB, name = "Beta", crc32 = 202L),
                ),
            )

            assertEquals(
                listOf("Alpha", "middle", "zeta"),
                session.inventory.value.items[folderA].orEmpty().map { it.name },
            )
            assertEquals(
                listOf("Beta", "delta"),
                session.inventory.value.items[folderB].orEmpty().map { it.name },
            )

            // Move movedItemId from folderA -> folderB with crc32 = 0L to verify fallback computation.
            session.mergeLiveInventoryUpdate(
                folders = emptyList(),
                items = listOf(
                    makeItem(id = movedItemId, parentId = folderB, name = "Charlie", crc32 = 0L),
                ),
            )

            assertEquals(
                listOf("Alpha", "zeta"),
                session.inventory.value.items[folderA].orEmpty().map { it.name },
            )
            val folderBItems = session.inventory.value.items[folderB].orEmpty()
            assertEquals(listOf("Beta", "Charlie", "delta"), folderBItems.map { it.name })
            val movedInB = folderBItems.single { it.id == movedItemId }
            assertEquals(folderB, movedInB.parentId)
            assertNotEquals(0L, movedInB.crc32)

            // Second move: folderB -> folderC verifies itemParentIndex tracked the first move.
            session.mergeLiveInventoryUpdate(
                folders = emptyList(),
                items = listOf(
                    makeItem(id = movedItemId, parentId = folderC, name = "Echo", crc32 = 303L),
                ),
            )

            assertFalse(session.inventory.value.items[folderB].orEmpty().any { it.id == movedItemId })
            assertEquals(
                listOf("Beta", "delta"),
                session.inventory.value.items[folderB].orEmpty().map { it.name },
            )
            val folderCItems = session.inventory.value.items[folderC].orEmpty()
            assertEquals(listOf("Echo"), folderCItems.map { it.name })
            assertEquals(303L, folderCItems.single().crc32)

            collectorJob.cancel()
            assertEquals(3, deliveries.size)
            assertTrue(folderB in deliveries[1].folderIds)
            assertTrue(folderC in deliveries[2].folderIds)
            assertEquals(1, deliveries[2].items.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun duplicateReplacementAndMultiHopWithinSingleBatch() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(noopHttp(), scope)
        try {
            val folderA = UUID.randomUUID()
            val folderB = UUID.randomUUID()
            val folderC = UUID.randomUUID()
            val itemReplace = UUID.randomUUID()
            val itemHop = UUID.randomUUID()

            session.mergeLiveInventoryUpdate(
                folders = emptyList(),
                items = listOf(
                    makeItem(id = itemReplace, parentId = folderA, name = "Original", crc32 = 1L),
                    makeItem(id = itemHop, parentId = folderA, name = "Hopper", crc32 = 2L),
                    makeItem(parentId = folderA, name = "banana", crc32 = 3L),
                ),
            )

            // Single batch:
            // - replaces itemReplace twice in folderA
            // - moves itemHop folderA -> folderB -> folderC
            // - adds mixed-case items to folderB
            // - includes null-UUID records that must be ignored
            session.mergeLiveInventoryUpdate(
                folders = emptyList(),
                items = listOf(
                    makeItem(id = Messages.NULL_UUID, parentId = folderA, name = "IgnoredNullId", crc32 = 1L),
                    makeItem(id = UUID.randomUUID(), parentId = Messages.NULL_UUID, name = "IgnoredNullParent", crc32 = 1L),
                    makeItem(id = itemReplace, parentId = folderA, name = "Intermediate", crc32 = 10L),
                    makeItem(id = itemReplace, parentId = folderA, name = "Apricot", crc32 = 20L),
                    makeItem(id = itemHop, parentId = folderB, name = "HopMid", crc32 = 30L),
                    makeItem(id = itemHop, parentId = folderC, name = "HopEnd", crc32 = 40L),
                    makeItem(parentId = folderB, name = "zebra", crc32 = 50L),
                    makeItem(parentId = folderB, name = "Apple", crc32 = 51L),
                    makeItem(parentId = folderB, name = "cherry", crc32 = 52L),
                ),
            )

            val itemsA = session.inventory.value.items[folderA].orEmpty()
            val itemsB = session.inventory.value.items[folderB].orEmpty()
            val itemsC = session.inventory.value.items[folderC].orEmpty()

            assertEquals(listOf("Apricot", "banana"), itemsA.map { it.name })
            assertEquals(20L, itemsA.single { it.id == itemReplace }.crc32)
            assertEquals(listOf("Apple", "cherry", "zebra"), itemsB.map { it.name })
            assertFalse(itemsB.any { it.id == itemHop })
            assertEquals(listOf("HopEnd"), itemsC.map { it.name })
            assertEquals(40L, itemsC.single().crc32)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bulkUpdateInventory100ItemBatchAgainst20kInventoryIsAccurateAndTouchesOnlyAffectedFolders() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ViewerSession(noopHttp(), scope)
        try {
            val folderCount = 200
            val itemsPerFolder = 100 // 20,000 total items
            val folderIds = List(folderCount) { UUID.randomUUID() }
            val initialItems = ArrayList<InventoryItem>(folderCount * itemsPerFolder)
            for (fIdx in 0 until folderCount) {
                val fid = folderIds[fIdx]
                for (iIdx in 0 until itemsPerFolder) {
                    initialItems.add(
                        makeItem(
                            parentId = fid,
                            name = "Item_${fIdx}_${iIdx.toString().padStart(3, '0')}",
                            crc32 = (fIdx * 1000L + iIdx + 1L),
                        ),
                    )
                }
            }
            session.mergeLiveInventoryUpdate(folders = emptyList(), items = initialItems)
            assertEquals(folderCount * itemsPerFolder, session.inventory.value.items.values.sumOf { it.size })

            // Prepare a 100-item BulkUpdateInventory batch: 30 cross-folder moves into 3 target folders,
            // 30 same-folder updates in 3 folders, and 40 new items delivered into 2 folders.
            fun buildBatch(round: Int): List<InventoryItem> {
                val batch = ArrayList<InventoryItem>(100)
                val targetMoveFolders = listOf(
                    folderIds[(round + 1) % folderCount],
                    folderIds[(round + 2) % folderCount],
                    folderIds[(round + 3) % folderCount],
                )
                for (i in 0 until 30) {
                    val srcItem = initialItems[i * itemsPerFolder + (round % 10)]
                    val dstFolder = targetMoveFolders[i % targetMoveFolders.size]
                    batch.add(srcItem.copy(parentId = dstFolder, name = "moved_${round}_$i", crc32 = 9000L + i))
                }
                for (i in 0 until 30) {
                    val srcItem = initialItems[(30 + (i % 3)) * itemsPerFolder + (i / 3)]
                    batch.add(srcItem.copy(name = "updated_${round}_$i", crc32 = 8000L + i))
                }
                val deliveryFolderA = folderIds[(60 + round) % folderCount]
                val deliveryFolderB = folderIds[(61 + round) % folderCount]
                for (i in 0 until 40) {
                    val dstFolder = if (i < 20) deliveryFolderA else deliveryFolderB
                    batch.add(makeItem(parentId = dstFolder, name = "new_${round}_$i", crc32 = 7000L + i))
                }
                return batch
            }

            // 75 successive 100-item batches (the former warmup + timed rounds, now
            // untimed). The last batch must leave every untouched folder's item list
            // instance-identical: only the move source/destination, same-folder update,
            // and delivery folders are copied and re-sorted, never the other ~190 folders
            // holding ~19k items. That bounded-work property is what the former median
            // nanoTime sample approximated, and it is exact on every runner.
            for (r in 0 until 74) {
                session.mergeLiveInventoryUpdate(folders = emptyList(), items = buildBatch(r))
            }
            val listsBeforeLastBatch = session.inventory.value.items.toMap()
            session.mergeLiveInventoryUpdate(folders = emptyList(), items = buildBatch(74))
            val listsAfterLastBatch = session.inventory.value.items
            val untouchedFolders = folderIds.count { fid ->
                listsAfterLastBatch[fid] === listsBeforeLastBatch[fid]
            }
            assertTrue(
                "100-item batch must not copy/re-sort untouched folders: " +
                    "$untouchedFolders of $folderCount folder lists untouched",
                untouchedFolders >= folderCount - 12,
            )

            // Each batch adds exactly 40 new items; moves and updates are net-zero.
            assertEquals(
                folderCount * itemsPerFolder + 75 * 40,
                session.inventory.value.items.values.sumOf { it.size },
            )

            // Verify every folder remains case-insensitively sorted and has no duplicate item IDs.
            for ((_, list) in session.inventory.value.items) {
                val names = list.map { it.name.lowercase() }
                assertEquals(names.sorted(), names)
                assertEquals(list.size, list.map { it.id }.toSet().size)
            }
        } finally {
            scope.cancel()
        }
    }
}
