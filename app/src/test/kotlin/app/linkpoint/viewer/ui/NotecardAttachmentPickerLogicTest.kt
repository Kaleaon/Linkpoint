package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class NotecardAttachmentPickerLogicTest {

    private fun testFolder(
        id: UUID = UUID.randomUUID(),
        parentId: UUID?,
        name: String,
        typeDefault: Int = -1,
    ): InventoryFolder = InventoryFolder(
        id = id,
        parentId = parentId,
        name = name,
        typeDefault = typeDefault,
        version = 1,
    )

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID,
        name: String,
        description: String = "",
        assetType: Int = InventoryActionLogic.ASSET_LANDMARK,
    ): InventoryItem = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetId = UUID.randomUUID(),
        assetType = assetType,
        invType = 0,
        description = description,
        ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
    )

    @Test
    fun browseFolderEntriesReturnsOnlyDirectChildrenAndSortedItems() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000701")
        val folderAId = UUID.fromString("00000000-0000-4000-8000-000000000702")
        val folderBId = UUID.fromString("00000000-0000-4000-8000-000000000703")
        val nestedId = UUID.fromString("00000000-0000-4000-8000-000000000704")

        val itemZ = testItem(parentId = rootId, name = "Zeta Landmark")
        val itemA = testItem(parentId = rootId, name = "Alpha Landmark")
        val nestedItem = testItem(parentId = nestedId, name = "Nested Item")

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to testFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8),
                folderBId to testFolder(id = folderBId, parentId = rootId, name = "Landmarks"),
                folderAId to testFolder(id = folderAId, parentId = rootId, name = "Accessories"),
                nestedId to testFolder(id = nestedId, parentId = folderAId, name = "Nested"),
            ),
            items = mapOf(
                rootId to listOf(itemZ, itemA),
                nestedId to listOf(nestedItem),
            ),
            loaded = setOf(rootId, folderAId, folderBId, nestedId),
        )

        val entries = NotecardAttachmentPickerLogic.browseFolderEntries(state, rootId, locale = Locale.US)
        assertFalse(entries.isGlobalSearch)
        assertEquals(listOf("Accessories", "Landmarks"), entries.folders.map { it.name })
        assertEquals(listOf("Alpha Landmark", "Zeta Landmark"), entries.items.map { it.name })
    }

    @Test
    fun filterEntriesMatchesFoldersAndItemsByNameAndDescriptionCaseInsensitively() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000711")
        val subId = UUID.fromString("00000000-0000-4000-8000-000000000712")
        val otherId = UUID.fromString("00000000-0000-4000-8000-000000000713")

        val nameMatch = testItem(parentId = subId, name = "Harbor Plaza", description = "Main square")
        val descMatch = testItem(parentId = otherId, name = "Boat Slip", description = "Near HARBOR pier")
        val miss = testItem(parentId = otherId, name = "Mountain Cabin", description = "Snowy ridge")

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to testFolder(id = rootId, parentId = null, name = "Harbor Root", typeDefault = 8),
                subId to testFolder(id = subId, parentId = rootId, name = "Harbor Gifts"),
                otherId to testFolder(id = otherId, parentId = rootId, name = "Other"),
            ),
            items = mapOf(
                subId to listOf(nameMatch),
                otherId to listOf(descMatch, miss),
            ),
            loaded = setOf(rootId, subId, otherId),
        )

        val result = NotecardAttachmentPickerLogic.filterEntries(state, rootId, "  hArBoR ", locale = Locale.US)
        assertTrue(result.isGlobalSearch)
        // Root folder is excluded from global search results
        assertEquals(listOf("Harbor Gifts"), result.folders.map { it.name })
        assertEquals(listOf("Boat Slip", "Harbor Plaza"), result.items.map { it.name })
    }

    @Test
    fun filterEntriesOffMainThreadRunsOnSuppliedDispatcherAndMatchesSyncOnLargeInventory() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000721")
        val folderCount = 20
        val itemsPerFolder = 1_000
        val folders = LinkedHashMap<UUID, InventoryFolder>(folderCount + 1)
        folders[rootId] = testFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8)
        val itemsByFolder = LinkedHashMap<UUID, List<InventoryItem>>(folderCount)

        for (f in 0 until folderCount) {
            val folderId = UUID(720L, f.toLong())
            val folderName = if (f % 5 == 0) "Target Folder $f" else "Regular Folder $f"
            folders[folderId] = testFolder(id = folderId, parentId = rootId, name = folderName)
            val list = ArrayList<InventoryItem>(itemsPerFolder)
            for (i in 0 until itemsPerFolder) {
                val isMatch = (f * itemsPerFolder + i) % 250 == 0
                val _ = list.add(
                    testItem(
                        id = UUID(721L + f.toLong(), i.toLong()),
                        parentId = folderId,
                        name = if (isMatch) "Lantern-$f-$i" else "Item-$f-$i",
                        description = if (i % 500 == 1) "Special LANTERN description" else "Standard item",
                    ),
                )
            }
            itemsByFolder[folderId] = list
        }

        val state = InventoryState(
            rootId = rootId,
            folders = folders,
            items = itemsByFolder,
            loaded = folders.keys,
        )

        val expected = NotecardAttachmentPickerLogic.filterEntries(
            state = state,
            currentFolderId = rootId,
            query = "lantern",
            locale = Locale.US,
        )
        assertTrue(expected.isGlobalSearch)
        assertTrue(expected.items.isNotEmpty())

        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                workerThread.set(Thread.currentThread().name)
                runnable.run()
            }.apply { name = "notecard-picker-offload-worker" }
        }
        try {
            val actual = NotecardAttachmentPickerLogic.filterEntriesOffMainThread(
                state = state,
                currentFolderId = rootId,
                query = "lantern",
                dispatcher = executor.asCoroutineDispatcher(),
                locale = Locale.US,
            )
            assertEquals(expected, actual)
            assertEquals("notecard-picker-offload-worker", workerThread.get())
            assertNotEquals(callerThread, workerThread.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun queryCoalescingDelayMsCoalescesSubsequentQueriesAndCrawlUpdates() {
        assertEquals(
            0L,
            InventoryActionLogic.queryCoalescingDelayMs(
                queryChanged = true,
                isCrawling = false,
                hasPreviousResult = false,
            ),
        )
        assertEquals(
            75L,
            InventoryActionLogic.queryCoalescingDelayMs(
                queryChanged = true,
                isCrawling = false,
                hasPreviousResult = true,
            ),
        )
        assertEquals(
            100L,
            InventoryActionLogic.queryCoalescingDelayMs(
                queryChanged = false,
                isCrawling = true,
                hasPreviousResult = true,
            ),
        )
        assertEquals(
            0L,
            InventoryActionLogic.queryCoalescingDelayMs(
                queryChanged = false,
                isCrawling = true,
                hasPreviousResult = false,
            ),
        )
    }
}
