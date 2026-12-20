package app.linkpoint.core

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class InventoryFolderReparentPruningTest {
    private val noopHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(200, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ) = HttpResponse(200, ByteArray(0))
    }

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID,
        name: String,
        assetType: Int = 6,
        invType: Int = 6,
    ) = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = invType,
        description = "",
        assetId = UUID.randomUUID(),
        creationDate = 1_700_000_000,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> getPrivateField(target: Any, name: String): T {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }

    @Test
    fun `moving folder F from A to B in one batch preserves descendants items loaded markers and indexes`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val rootId = UUID(0, 1)
            val aId = UUID(0, 10)
            val bId = UUID(0, 20)
            val fId = UUID(0, 30)
            val gId = UUID(0, 40)
            val hId = UUID(0, 50)

            val rootFolder = InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1)
            val folderA = InventoryFolder(aId, rootId, "Folder A", typeDefault = -1, version = 1)
            val folderB = InventoryFolder(bId, rootId, "Folder B", typeDefault = -1, version = 1)
            val folderF = InventoryFolder(fId, aId, "Folder F", typeDefault = -1, version = 1)
            val folderG = InventoryFolder(gId, fId, "Folder G", typeDefault = -1, version = 1)
            val folderH = InventoryFolder(hId, gId, "Folder H", typeDefault = -1, version = 1)

            val itemF = testItem(parentId = fId, name = "Item F")
            val itemG = testItem(parentId = gId, name = "Item G")
            val landmarkG = testItem(parentId = gId, name = "Home Landmark", assetType = 3, invType = 3)
            val itemH = testItem(parentId = hId, name = "Item H")

            // Seed initial tree and loaded items.
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(rootFolder, folderA, folderB, folderF, folderG, folderH),
                newItems = mapOf(
                    aId to emptyList(),
                    bId to emptyList(),
                    fId to listOf(itemF),
                    gId to listOf(itemG, landmarkG),
                    hId to listOf(itemH),
                ),
                refreshedParents = setOf(rootId, aId, bId, fId, gId, hId),
            )

            // Refresh A (without F) and B (with F reparented to B) in one batch.
            val movedF = folderF.copy(parentId = bId, version = 2)
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(movedF),
                newItems = mapOf(
                    aId to emptyList(),
                    bId to emptyList(),
                ),
                refreshedParents = setOf(aId, bId),
            )

            val inv = session.inventory.value
            assertEquals(bId, inv.folders[fId]?.parentId)
            assertEquals(fId, inv.folders[gId]?.parentId)
            assertEquals(gId, inv.folders[hId]?.parentId)

            assertTrue(fId in inv.loaded)
            assertTrue(gId in inv.loaded)
            assertTrue(hId in inv.loaded)

            assertEquals(listOf(itemF), inv.items[fId])
            assertEquals(listOf(itemG, landmarkG), inv.items[gId])
            assertEquals(listOf(itemH), inv.items[hId])

            val itemParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "itemParentIndex")
            assertEquals(fId, itemParentIndex[itemF.id])
            assertEquals(gId, itemParentIndex[itemG.id])
            assertEquals(gId, itemParentIndex[landmarkG.id])
            assertEquals(hId, itemParentIndex[itemH.id])

            val folderParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "folderParentIndex")
            assertEquals(bId, folderParentIndex[fId])
            assertEquals(fId, folderParentIndex[gId])
            assertEquals(gId, folderParentIndex[hId])

            val folderChildrenIndex = getPrivateField<HashMap<UUID, LinkedHashSet<UUID>>>(session, "folderChildrenIndex")
            assertFalse(fId in folderChildrenIndex[aId].orEmpty())
            assertTrue(fId in folderChildrenIndex[bId].orEmpty())
            assertTrue(gId in folderChildrenIndex[fId].orEmpty())
            assertTrue(hId in folderChildrenIndex[gId].orEmpty())

            assertEquals(listOf(landmarkG), inv.landmarkIndex.candidatesByFolder[gId])
            assertEquals(landmarkG, inv.landmarkIndex.targetById[landmarkG.id])

            assertFalse(getPrivateField<Boolean>(session, "folderIndexDirty"))
            assertFalse(inv.isItemByIdInitialized())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `deleting folder F from A while reparenting child G to B keeps G subtree intact`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val rootId = UUID(1, 1)
            val aId = UUID(1, 10)
            val bId = UUID(1, 20)
            val fId = UUID(1, 30)
            val gId = UUID(1, 40)
            val hId = UUID(1, 50)
            val kId = UUID(1, 60)

            val rootFolder = InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1)
            val folderA = InventoryFolder(aId, rootId, "Folder A", typeDefault = -1, version = 1)
            val folderB = InventoryFolder(bId, rootId, "Folder B", typeDefault = -1, version = 1)
            val folderF = InventoryFolder(fId, aId, "Folder F", typeDefault = -1, version = 1)
            val folderG = InventoryFolder(gId, fId, "Folder G", typeDefault = -1, version = 1)
            val folderH = InventoryFolder(hId, gId, "Folder H", typeDefault = -1, version = 1)
            val folderK = InventoryFolder(kId, fId, "Folder K", typeDefault = -1, version = 1)

            val landmarkF = testItem(parentId = fId, name = "Landmark F", assetType = 3, invType = 3)
            val landmarkK = testItem(parentId = kId, name = "Landmark K", assetType = 3, invType = 3)
            val itemG = testItem(parentId = gId, name = "Item G")
            val landmarkH = testItem(parentId = hId, name = "Landmark H", assetType = 3, invType = 3)

            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(rootFolder, folderA, folderB, folderF, folderG, folderH, folderK),
                newItems = mapOf(
                    aId to emptyList(),
                    bId to emptyList(),
                    fId to listOf(landmarkF),
                    kId to listOf(landmarkK),
                    gId to listOf(itemG),
                    hId to listOf(landmarkH),
                ),
                refreshedParents = setOf(rootId, aId, bId, fId, gId, hId, kId),
            )

            // F is deleted from A, while F's child G is reparented to B in the same batch.
            val movedG = folderG.copy(parentId = bId, version = 2)
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(movedG),
                newItems = mapOf(
                    aId to emptyList(),
                    bId to emptyList(),
                ),
                refreshedParents = setOf(aId, bId),
            )

            val inv = session.inventory.value
            // F and its unmoved child K are removed.
            assertNull(inv.folders[fId])
            assertNull(inv.folders[kId])
            assertNull(inv.items[fId])
            assertNull(inv.items[kId])
            assertFalse(fId in inv.loaded)
            assertFalse(kId in inv.loaded)

            // G and its descendant H remain intact under B.
            assertEquals(bId, inv.folders[gId]?.parentId)
            assertEquals(gId, inv.folders[hId]?.parentId)
            assertEquals(listOf(itemG), inv.items[gId])
            assertEquals(listOf(landmarkH), inv.items[hId])
            assertTrue(gId in inv.loaded)
            assertTrue(hId in inv.loaded)

            val itemParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "itemParentIndex")
            assertNull(itemParentIndex[landmarkF.id])
            assertNull(itemParentIndex[landmarkK.id])
            assertEquals(gId, itemParentIndex[itemG.id])
            assertEquals(hId, itemParentIndex[landmarkH.id])

            val folderParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "folderParentIndex")
            assertNull(folderParentIndex[fId])
            assertNull(folderParentIndex[kId])
            assertEquals(bId, folderParentIndex[gId])
            assertEquals(gId, folderParentIndex[hId])

            val folderChildrenIndex = getPrivateField<HashMap<UUID, LinkedHashSet<UUID>>>(session, "folderChildrenIndex")
            assertFalse(fId in folderChildrenIndex[aId].orEmpty())
            assertNull(folderChildrenIndex[fId])
            assertNull(folderChildrenIndex[kId])
            assertTrue(gId in folderChildrenIndex[bId].orEmpty())
            assertTrue(hId in folderChildrenIndex[gId].orEmpty())

            assertNull(inv.landmarkIndex.candidatesByFolder[fId])
            assertNull(inv.landmarkIndex.candidatesByFolder[kId])
            assertNull(inv.landmarkIndex.targetById[landmarkF.id])
            assertNull(inv.landmarkIndex.targetById[landmarkK.id])
            assertEquals(listOf(landmarkH), inv.landmarkIndex.candidatesByFolder[hId])
            assertEquals(landmarkH, inv.landmarkIndex.targetById[landmarkH.id])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `refreshing A without F while F itself is in refreshedParents does not wipe F or its items`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val rootId = UUID(2, 1)
            val aId = UUID(2, 10)
            val fId = UUID(2, 20)
            val gId = UUID(2, 30)

            val rootFolder = InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1)
            val folderA = InventoryFolder(aId, rootId, "Folder A", typeDefault = -1, version = 1)
            val folderF = InventoryFolder(fId, aId, "Folder F", typeDefault = -1, version = 1)
            val folderG = InventoryFolder(gId, fId, "Folder G", typeDefault = -1, version = 1)

            val initialItemF = testItem(parentId = fId, name = "Initial Item F")
            val itemG = testItem(parentId = gId, name = "Item G")
            val landmarkG = testItem(parentId = gId, name = "Landmark G", assetType = 3, invType = 3)

            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(rootFolder, folderA, folderF, folderG),
                newItems = mapOf(
                    aId to emptyList(),
                    fId to listOf(initialItemF),
                    gId to listOf(itemG, landmarkG),
                ),
                refreshedParents = setOf(rootId, aId, fId, gId),
            )

            // A is refreshed without F, while F itself is refreshed directly in the same batch.
            val refreshedItemF = testItem(parentId = fId, name = "Refreshed Item F")
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(folderG),
                newItems = mapOf(
                    aId to emptyList(),
                    fId to listOf(refreshedItemF),
                ),
                refreshedParents = setOf(aId, fId),
            )

            val inv = session.inventory.value
            assertEquals(folderF, inv.folders[fId])
            assertEquals(folderG, inv.folders[gId])
            assertTrue(fId in inv.loaded)
            assertTrue(gId in inv.loaded)
            assertEquals(listOf(refreshedItemF), inv.items[fId])
            assertEquals(listOf(itemG, landmarkG), inv.items[gId])

            val itemParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "itemParentIndex")
            assertNull(itemParentIndex[initialItemF.id])
            assertEquals(fId, itemParentIndex[refreshedItemF.id])
            assertEquals(gId, itemParentIndex[itemG.id])
            assertEquals(gId, itemParentIndex[landmarkG.id])
            assertEquals(listOf(landmarkG), inv.landmarkIndex.candidatesByFolder[gId])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `genuinely deleted folder without reparenting is removed from state and all indexes`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val rootId = UUID(3, 1)
            val aId = UUID(3, 10)
            val fId = UUID(3, 20)
            val gId = UUID(3, 30)

            val rootFolder = InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1)
            val folderA = InventoryFolder(aId, rootId, "Folder A", typeDefault = -1, version = 1)
            val folderF = InventoryFolder(fId, aId, "Folder F", typeDefault = -1, version = 1)
            val folderG = InventoryFolder(gId, fId, "Folder G", typeDefault = -1, version = 1)

            val itemF = testItem(parentId = fId, name = "Item F")
            val landmarkG = testItem(parentId = gId, name = "Landmark G", assetType = 3, invType = 3)

            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(rootFolder, folderA, folderF, folderG),
                newItems = mapOf(
                    aId to emptyList(),
                    fId to listOf(itemF),
                    gId to listOf(landmarkG),
                ),
                refreshedParents = setOf(rootId, aId, fId, gId),
            )

            // Refresh A with no children: F and its descendant G must be completely removed.
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = emptyList(),
                newItems = mapOf(aId to emptyList()),
                refreshedParents = setOf(aId),
            )

            val inv = session.inventory.value
            assertNull(inv.folders[fId])
            assertNull(inv.folders[gId])
            assertNull(inv.items[fId])
            assertNull(inv.items[gId])
            assertFalse(fId in inv.loaded)
            assertFalse(gId in inv.loaded)

            val itemParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "itemParentIndex")
            assertNull(itemParentIndex[itemF.id])
            assertNull(itemParentIndex[landmarkG.id])

            val folderParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "folderParentIndex")
            assertNull(folderParentIndex[fId])
            assertNull(folderParentIndex[gId])

            val folderChildrenIndex = getPrivateField<HashMap<UUID, LinkedHashSet<UUID>>>(session, "folderChildrenIndex")
            assertFalse(fId in folderChildrenIndex[aId].orEmpty())
            assertNull(folderChildrenIndex[fId])
            assertNull(folderChildrenIndex[gId])

            val folderAccessOrder = getPrivateField<LinkedHashSet<UUID>>(session, "folderAccessOrder")
            assertFalse(fId in folderAccessOrder)
            assertFalse(gId in folderAccessOrder)

            assertNull(inv.landmarkIndex.candidatesByFolder[gId])
            assertNull(inv.landmarkIndex.targetById[landmarkG.id])
            assertFalse(getPrivateField<Boolean>(session, "folderIndexDirty"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `invalid self-parent link in mergedFolders does not create a self-loop in folder indexes`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(noopHttp, scope)
            val rootId = UUID(4, 1)
            val aId = UUID(4, 10)
            val fId = UUID(4, 20)

            val rootFolder = InventoryFolder(rootId, null, "My Inventory", typeDefault = 8, version = 1)
            val folderA = InventoryFolder(aId, rootId, "Folder A", typeDefault = -1, version = 1)
            val folderF = InventoryFolder(fId, aId, "Folder F", typeDefault = -1, version = 1)

            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(rootFolder, folderA, folderF),
                newItems = mapOf(aId to emptyList(), fId to emptyList()),
                refreshedParents = setOf(rootId, aId, fId),
            )

            // Malformed server payload sets F's parentId to itself.
            session.applyFetchedInventoryBatchForTest(
                folderUpdates = listOf(folderF.copy(parentId = fId)),
                newItems = mapOf(aId to emptyList()),
                refreshedParents = setOf(aId),
            )

            val folderParentIndex = getPrivateField<HashMap<UUID, UUID>>(session, "folderParentIndex")
            val folderChildrenIndex = getPrivateField<HashMap<UUID, LinkedHashSet<UUID>>>(session, "folderChildrenIndex")
            assertNull(folderParentIndex[fId])
            assertFalse(fId in folderChildrenIndex[fId].orEmpty())
            assertFalse(fId in folderChildrenIndex[aId].orEmpty())
            assertFalse(getPrivateField<Boolean>(session, "folderIndexDirty"))
        } finally {
            scope.cancel()
        }
    }
}
