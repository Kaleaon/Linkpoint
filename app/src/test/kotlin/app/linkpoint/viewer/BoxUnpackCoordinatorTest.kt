package app.linkpoint.viewer

import app.linkpoint.core.model.InventoryDeliveryEvent
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.TaskInventoryItem
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ui.worldActionUnpackStatusMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class BoxUnpackCoordinatorTest {

    private val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val parentFolderId = UUID.fromString("22222222-2222-4222-8222-222222222222")
    private val receivedFolderId = UUID.fromString("33333333-3333-4333-8333-333333333333")
    private val destFolderId = UUID.fromString("44444444-4444-4444-8444-444444444444")

    private fun testTiming(): BoxUnpackTiming = BoxUnpackTiming(
        rezPollAttempts = 4,
        rezPollDelayMs = 100L,
        taskInventoryPollAttempts = 4,
        taskInventoryPollDelayMs = 100L,
        copyItemDelayMs = 10L,
        verifyPollIntervalMs = 100L,
        verifyIdleTimeoutMs = 300L,
        verifyMaxTimeoutMs = 1_000L,
    )

    private fun sampleBoxItem(
        name: String = "Cyberpunk Outfit Box",
        ownerMask: Long = InventoryItem.PERM_COPY,
    ): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentFolderId,
        name = name,
        assetType = 6,
        invType = 6,
        description = "",
        assetId = UUID.randomUUID(),
        ownerMask = ownerMask,
    )

    private fun sampleTaskItems(
        count: Int,
        noCopyIndex: Int = -1,
    ): List<TaskInventoryItem> = (0 until count).map { idx ->
        TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "Item ${idx + 1}",
            description = "",
            assetType = 5,
            invType = 5,
            ownerMask = if (idx == noCopyIndex) 0L else InventoryItem.PERM_COPY,
        )
    }

    private class FakeBoxUnpackGateway(
        var connected: Boolean = true,
        val selfUuid: UUID? = UUID.fromString("11111111-1111-4111-8111-111111111111"),
        val receivedFolder: UUID = UUID.fromString("33333333-3333-4333-8333-333333333333"),
    ) : BoxUnpackGateway {
        val sceneObjects = mutableListOf<SimObject>()
        val props = mutableMapOf<UUID, ObjectPropertiesInfo>()
        val taskStates = mutableMapOf<UUID, TaskInventoryLoadState>()
        val taskInvs = mutableMapOf<UUID, List<TaskInventoryItem>>()
        val folderItems = mutableMapOf<UUID, MutableSet<UUID>>()
        val deliveriesFlow = MutableSharedFlow<InventoryDeliveryEvent>(
            extraBufferCapacity = 32,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        val rezCalls = mutableListOf<InventoryItem>()
        val createFolderCalls = mutableListOf<Pair<UUID, String>>()
        val copyCalls = mutableListOf<Triple<Long, UUID, UUID>>()
        val takeCalls = mutableListOf<Long>()
        val wearCalls = mutableListOf<UUID>()
        val fetchHistory = mutableListOf<Pair<UUID, Boolean>>()
        var fetchCalls: Int = 0

        var onResolveInventoryItem: (InventoryItem) -> InventoryItem = { it }
        var onIsWritableUnpackParent: (InventoryItem) -> Boolean = { true }
        var onRez: (InventoryItem) -> Vec3 = { Vec3(128f, 128f, 30f) }
        var onCreateFolder: suspend (UUID, String) -> UUID = { _, _ ->
            UUID.fromString("44444444-4444-4444-8444-444444444444")
        }
        var onFetchFolder: suspend (UUID, Int) -> Unit = { _, _ -> }
        var onWearFolder: (UUID) -> Int = { 2 }

        override fun isConnected(): Boolean = connected
        override fun selfId(): UUID? = selfUuid
        override fun sceneSnapshot(): List<SimObject> = sceneObjects.toList()
        override fun objectProperties(): Map<UUID, ObjectPropertiesInfo> = props.toMap()
        override fun taskInventoryStates(): Map<UUID, TaskInventoryLoadState> = taskStates.toMap()
        override fun taskInventories(): Map<UUID, List<TaskInventoryItem>> = taskInvs.toMap()
        override val inventoryDeliveries: SharedFlow<InventoryDeliveryEvent> = deliveriesFlow
        override fun folderItemIds(folderId: UUID): Set<UUID> = folderItems[folderId]?.toSet().orEmpty()
        override fun resolveInventoryItem(item: InventoryItem): InventoryItem = onResolveInventoryItem(item)
        override fun isWritableUnpackParent(item: InventoryItem): Boolean = onIsWritableUnpackParent(item)
        override fun receivedItemsOrObjectsFolderId(): UUID = receivedFolder

        override fun rezInventoryItem(item: InventoryItem): Vec3 {
            rezCalls += item
            return onRez(item)
        }

        override fun inspectObject(localId: Long) = Unit

        override fun requestTaskInventory(localId: Long) = Unit

        override suspend fun createInventoryFolderAsync(parentId: UUID, name: String): UUID {
            createFolderCalls += parentId to name
            return onCreateFolder(parentId, name)
        }

        override fun copyTaskInventoryToFolder(localId: Long, folderId: UUID, itemId: UUID) {
            copyCalls += Triple(localId, folderId, itemId)
        }

        override suspend fun fetchInventoryFolder(folderId: UUID, force: Boolean) {
            fetchCalls++
            fetchHistory += folderId to force
            onFetchFolder(folderId, fetchCalls)
        }

        override fun takeObject(localId: Long) {
            takeCalls += localId
        }

        override fun wearFolderOutfitItems(folderId: UUID): Int {
            wearCalls += folderId
            return onWearFolder(folderId)
        }

        fun addFolderItem(folderId: UUID, itemId: UUID = UUID.randomUUID()): UUID {
            folderItems.getOrPut(folderId) { LinkedHashSet() }.add(itemId)
            return itemId
        }
    }

    @Test
    fun unpackBoxItemWaitsForAllExpectedItemsBeforeCallingTakeObject() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val rezzedFullId = UUID.randomUUID()
        val rezzedObj = SimObject(
            localId = 500L,
            fullId = rezzedFullId,
            ownerId = selfId,
            position = Vec3(128f, 128f, 30f),
        )
        val boxItems = sampleTaskItems(count = 3)
        gateway.onRez = {
            gateway.sceneObjects += rezzedObj
            gateway.props[rezzedFullId] = ObjectPropertiesInfo(
                objectId = rezzedFullId,
                name = "Cyberpunk Outfit Box",
                ownerId = selfId,
            )
            gateway.taskStates[rezzedFullId] = TaskInventoryLoadState.Loaded(boxItems)
            Vec3(128f, 128f, 30f)
        }
        gateway.onCreateFolder = { _, _ -> destFolderId }

        var takeCountAfterFirstItem = -1
        var takeCountAfterSecondItem = -1
        gateway.onFetchFolder = { folderId, attempt ->
            when (attempt) {
                1 -> {
                    val _ = gateway.addFolderItem(folderId)
                    // Also emit unrelated parent-folder deliveries; must not trigger early takeObject.
                    val _ = gateway.deliveriesFlow.tryEmit(
                        InventoryDeliveryEvent(
                            folderIds = setOf(parentFolderId),
                            items = listOf(
                                InventoryItem(
                                    id = UUID.randomUUID(),
                                    parentId = parentFolderId,
                                    name = "Unrelated 1",
                                    assetType = 5,
                                    invType = 5,
                                    description = "",
                                    assetId = UUID.randomUUID(),
                                ),
                                InventoryItem(
                                    id = UUID.randomUUID(),
                                    parentId = parentFolderId,
                                    name = "Unrelated 2",
                                    assetType = 5,
                                    invType = 5,
                                    description = "",
                                    assetId = UUID.randomUUID(),
                                ),
                            ),
                        ),
                    )
                    takeCountAfterFirstItem = gateway.takeCalls.size
                }

                2 -> {
                    takeCountAfterSecondItem = gateway.takeCalls.size
                    val _ = gateway.addFolderItem(folderId)
                }

                3 -> {
                    val _ = gateway.addFolderItem(folderId)
                }
            }
        }

        var succeededCount = 0
        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
            onUnpackSucceeded = { succeededCount++ },
        )

        coordinator.unpackBoxItem(sampleBoxItem())
        advanceUntilIdle()

        assertEquals("Must not call takeObject after only 1 item", 0, takeCountAfterFirstItem)
        assertEquals("Must not call takeObject after only 2 items", 0, takeCountAfterSecondItem)
        assertEquals("Must call takeObject once all 3 items are verified", listOf(500L), gateway.takeCalls)
        assertEquals(1, succeededCount)

        val finalState = coordinator.unpackProgress.value
        assertTrue("Expected Done state, got $finalState", finalState is UnpackProgressState.Done)
        assertTrue((finalState as UnpackProgressState.Done).summary.contains("3 items"))
    }

    @Test
    fun unpackBoxItemKeepsBoxInWorldAndReportsPartialCountsOnTimeout() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val rezzedFullId = UUID.randomUUID()
        val rezzedObj = SimObject(
            localId = 501L,
            fullId = rezzedFullId,
            ownerId = selfId,
            position = Vec3(128f, 128f, 30f),
        )
        val boxItems = sampleTaskItems(count = 3, noCopyIndex = 1)
        gateway.onRez = {
            gateway.sceneObjects += rezzedObj
            gateway.props[rezzedFullId] = ObjectPropertiesInfo(
                objectId = rezzedFullId,
                name = "Rare Outfit Box",
                ownerId = selfId,
            )
            gateway.taskStates[rezzedFullId] = TaskInventoryLoadState.Loaded(boxItems)
            Vec3(128f, 128f, 30f)
        }
        gateway.onCreateFolder = { _, _ -> destFolderId }
        gateway.onFetchFolder = { folderId, attempt ->
            if (attempt == 1) {
                // Only 1 of 3 items arrives before timeout.
                val _ = gateway.addFolderItem(folderId)
            }
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem("Rare Outfit Box"))
        advanceUntilIdle()

        assertTrue("Must keep box in-world when fewer than expected items arrive", gateway.takeCalls.isEmpty())
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Unconfirmed state, got $state", state is UnpackProgressState.Unconfirmed)
        val unconfirmed = state as UnpackProgressState.Unconfirmed
        assertEquals(501L, unconfirmed.boxLocalId)
        assertTrue(unconfirmed.hasNoCopyContents)
        assertTrue("Reason should report verified vs expected counts", unconfirmed.reason.contains("1 of 3"))
    }

    @Test
    fun unpackBoxItemReturnsBoxAndEmitsErrorWhenFolderCreationFails() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val rezzedFullId = UUID.randomUUID()
        val rezzedObj = SimObject(
            localId = 502L,
            fullId = rezzedFullId,
            ownerId = selfId,
            position = Vec3(128f, 128f, 30f),
        )
        val boxItems = sampleTaskItems(count = 2)
        gateway.onRez = {
            gateway.sceneObjects += rezzedObj
            gateway.props[rezzedFullId] = ObjectPropertiesInfo(
                objectId = rezzedFullId,
                name = "Failing Folder Box",
                ownerId = selfId,
            )
            gateway.taskStates[rezzedFullId] = TaskInventoryLoadState.Loaded(boxItems)
            Vec3(128f, 128f, 30f)
        }
        gateway.onCreateFolder = { _, _ -> throw IllegalStateException("folder create failed") }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem("Failing Folder Box"))
        advanceUntilIdle()

        assertEquals("Must return rezzed box via takeObject on folder creation failure", listOf(502L), gateway.takeCalls)
        assertTrue("Must never fall back to copying into parent folder", gateway.copyCalls.isEmpty())
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state, got $state", state is UnpackProgressState.Error)
        assertEquals("Failing Folder Box", (state as UnpackProgressState.Error).itemName)
    }

    @Test
    fun unpackRezzedObjectEmitsErrorWhenFolderCreationFails() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val objFullId = UUID.randomUUID()
        val obj = SimObject(localId = 599L, fullId = objFullId, ownerId = selfId)
        gateway.taskStates[objFullId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 2))
        gateway.onCreateFolder = { _, _ -> throw IllegalStateException("folder create failed") }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackRezzedObject(obj, displayName = "World Vendor Box", alsoWear = false)
        advanceUntilIdle()

        assertTrue("Must never fall back to copying into parent folder", gateway.copyCalls.isEmpty())
        assertTrue("Must never take already-rezzed world object", gateway.takeCalls.isEmpty())
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state, got $state", state is UnpackProgressState.Error)
        assertEquals("World Vendor Box", (state as UnpackProgressState.Error).itemName)
    }

    @Test
    fun unpackRezzedObjectEmitsErrorWhenZeroItemsArrive() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val objFullId = UUID.randomUUID()
        val obj = SimObject(localId = 600L, fullId = objFullId, ownerId = selfId)
        gateway.taskStates[objFullId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 2))
        gateway.onCreateFolder = { _, _ -> destFolderId }
        // fetchInventoryFolder succeeds, but zero items ever arrive in destFolderId.
        gateway.onFetchFolder = { _, _ -> }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackRezzedObject(obj, displayName = "Empty Delivery Box", alsoWear = true)
        advanceUntilIdle()

        assertTrue("Must not wear items when zero items arrived", gateway.wearCalls.isEmpty())
        assertTrue("Must never take already-rezzed world object", gateway.takeCalls.isEmpty())
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state instead of Done, got $state", state is UnpackProgressState.Error)
        assertTrue((state as UnpackProgressState.Error).reason.contains("0 of 2"))
    }

    @Test
    fun unpackRezzedObjectWaitsForAllExpectedItemsBeforeWearing() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val objFullId = UUID.randomUUID()
        val obj = SimObject(localId = 601L, fullId = objFullId, ownerId = selfId)
        gateway.taskStates[objFullId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 3))
        gateway.onCreateFolder = { _, _ -> destFolderId }

        var wearCallsBeforeAllItems = -1
        gateway.onFetchFolder = { folderId, attempt ->
            when (attempt) {
                1 -> {
                    val _ = gateway.addFolderItem(folderId)
                    wearCallsBeforeAllItems = gateway.wearCalls.size
                }

                3 -> {
                    // Delayed arrival extends idle timeout without timing out.
                    val _ = gateway.addFolderItem(folderId)
                    wearCallsBeforeAllItems = gateway.wearCalls.size
                }

                5 -> {
                    val _ = gateway.addFolderItem(folderId)
                }
            }
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackRezzedObject(obj, displayName = "Outfit Vendor Box", alsoWear = true)
        advanceUntilIdle()

        assertEquals("Must not wear before all items arrive", 0, wearCallsBeforeAllItems)
        assertEquals(listOf(destFolderId), gateway.wearCalls)
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Done state, got $state", state is UnpackProgressState.Done)
        assertTrue((state as UnpackProgressState.Done).summary.contains("wearing 2 items"))
    }

    @Test
    fun unpackRezzedObjectStopsAtBoundedMaxTimeoutWhenItemsTrickleIndefinitely() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val objFullId = UUID.randomUUID()
        val obj = SimObject(localId = 602L, fullId = objFullId, ownerId = selfId)
        gateway.taskStates[objFullId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 50))
        gateway.onCreateFolder = { _, _ -> destFolderId }
        // Trickle 1 item on every single poll so idleMs keeps resetting; verifyMaxTimeoutMs must bound it.
        gateway.onFetchFolder = { folderId, _ ->
            val _ = gateway.addFolderItem(folderId)
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackRezzedObject(obj, displayName = "Huge Box", alsoWear = false)
        advanceUntilIdle()

        assertEquals("Polling must terminate at verifyMaxTimeoutMs (10 polls of 100ms)", 10, gateway.fetchCalls)
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state on partial timeout, got $state", state is UnpackProgressState.Error)
        assertTrue((state as UnpackProgressState.Error).reason.contains("10 of 50"))
    }

    @Test
    fun singleFlightRejectsOverlappingUnpackWithoutOverwritingProgress() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val firstObjId = UUID.randomUUID()
        val secondObjId = UUID.randomUUID()
        val firstObj = SimObject(localId = 700L, fullId = firstObjId, ownerId = selfId)
        val secondObj = SimObject(localId = 701L, fullId = secondObjId, ownerId = selfId)
        gateway.taskStates[firstObjId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 1))
        gateway.taskStates[secondObjId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 1))
        gateway.onCreateFolder = { _, _ -> destFolderId }
        gateway.onFetchFolder = { folderId, _ ->
            val _ = gateway.addFolderItem(folderId)
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackRezzedObject(firstObj, displayName = "First Box")
        runCurrent()
        val activeState = coordinator.unpackProgress.value
        assertTrue(activeState is UnpackProgressState.Working)
        assertEquals("First Box", (activeState as UnpackProgressState.Working).itemName)
        assertTrue(coordinator.isBusy())

        // Attempt overlapping unpackRezzedObject and unpackBoxItem while first is active.
        coordinator.unpackRezzedObject(secondObj, displayName = "Second Box")
        coordinator.unpackBoxItem(sampleBoxItem("Third Box"))
        advanceTimeBy(20L)

        // Progress must still belong to First Box and no second rez/copy was launched.
        val duringState = coordinator.unpackProgress.value
        assertTrue(duringState is UnpackProgressState.Working)
        assertEquals("First Box", (duringState as UnpackProgressState.Working).itemName)
        assertTrue("Overlapping unpackBoxItem must not rez", gateway.rezCalls.isEmpty())

        advanceUntilIdle()
        assertFalse(coordinator.isBusy())
        assertEquals(
            "Only First Box's item should have been copied",
            listOf(700L),
            gateway.copyCalls.map { it.first },
        )
        val doneState = coordinator.unpackProgress.value
        assertTrue(doneState is UnpackProgressState.Done)
        assertEquals("First Box", (doneState as UnpackProgressState.Done).itemName)
    }

    @Test
    fun worldActionUnpackStatusMessageMapsAllStates() {
        assertNull(worldActionUnpackStatusMessage(UnpackProgressState.Idle))
        assertEquals(
            "Verifying copied items (2/3)…",
            worldActionUnpackStatusMessage(UnpackProgressState.Working("Box", "Verifying copied items (2/3)…")),
        )
        assertEquals(
            "Copied 3 items into \"Box\".",
            worldActionUnpackStatusMessage(UnpackProgressState.Done("Box", "Copied 3 items into \"Box\".")),
        )
        assertEquals(
            "Verified 1 of 3 items in \"Box\" before timeout, so the box stayed in-world.",
            worldActionUnpackStatusMessage(
                UnpackProgressState.Unconfirmed(
                    itemName = "Box",
                    reason = "Verified 1 of 3 items in \"Box\" before timeout, so the box stayed in-world.",
                    boxLocalId = 42L,
                ),
            ),
        )
        assertEquals(
            "No items arrived in \"Box\".",
            worldActionUnpackStatusMessage(UnpackProgressState.Error("Box", "No items arrived in \"Box\".")),
        )
    }

    @Test
    fun unpackBoxItemForceRefreshesParentFolderWhenNoCopyBoxRezTimesOut() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        // onRez does not spawn any world object, simulating a no-build or full parcel rejection.
        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem(name = "No-Copy Gacha Box", ownerMask = 0x00082000L))
        advanceUntilIdle()

        assertEquals(
            "Must force-refresh parent folder when a no-copy box fails to rez",
            listOf(parentFolderId to true),
            gateway.fetchHistory,
        )
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state, got $state", state is UnpackProgressState.Error)
        assertTrue((state as UnpackProgressState.Error).reason.contains("Box did not rez here"))
    }

    @Test
    fun unpackBoxItemDoesNotForceRefreshParentFolderWhenCopyableBoxRezTimesOut() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem(name = "Copyable Outfit Box", ownerMask = InventoryItem.PERM_COPY))
        advanceUntilIdle()

        assertTrue(
            "Copyable box rez timeout must not unnecessarily force-refresh parent folder",
            gateway.fetchHistory.isEmpty(),
        )
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state, got $state", state is UnpackProgressState.Error)
    }

    @Test
    fun unpackBoxItemStillReportsRezErrorWhenNoCopyParentRefreshFails() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        gateway.onFetchFolder = { _, _ -> throw IllegalStateException("folder refresh failed") }
        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem(name = "No-Copy Rare Box", ownerMask = 0x00082000L))
        advanceUntilIdle()

        assertEquals(listOf(parentFolderId to true), gateway.fetchHistory)
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state, got $state", state is UnpackProgressState.Error)
        assertTrue((state as UnpackProgressState.Error).reason.contains("Box did not rez here"))
    }

    @Test
    fun isWritableUnpackParentFolderRejectsLibraryCofTrashAndZeroUuid() {
        val personalRootId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val personalObjectsId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa06")
        val personalReceivedId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa50")
        val cofId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa46")
        val cofSubfolderId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa47")
        val trashId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa14")
        val trashSubfolderId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa15")
        val libraryRootId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
        val librarySubfolderId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbb01")
        val libraryOwnerId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbb99")

        val inventory = InventoryState(
            rootId = personalRootId,
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
            folders = mapOf(
                personalRootId to InventoryFolder(personalRootId, null, "My Inventory", 8, 0),
                personalObjectsId to InventoryFolder(personalObjectsId, personalRootId, "Objects", 6, 0),
                personalReceivedId to InventoryFolder(personalReceivedId, personalRootId, "Received Items", 50, 0),
                cofId to InventoryFolder(cofId, personalRootId, "Current Outfit", 46, 0),
                cofSubfolderId to InventoryFolder(cofSubfolderId, cofId, "Nested COF", -1, 0),
                trashId to InventoryFolder(trashId, personalRootId, "Trash", 14, 0),
                trashSubfolderId to InventoryFolder(trashSubfolderId, trashId, "Nested Trash", -1, 0),
                libraryRootId to InventoryFolder(libraryRootId, null, "Library", -1, 0),
                librarySubfolderId to InventoryFolder(librarySubfolderId, libraryRootId, "Clothing", 6, 0),
            ),
        )

        fun boxIn(folderId: UUID, ownerId: UUID = selfId): InventoryItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Starter Box",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = ownerId,
        )

        assertTrue(isWritableUnpackParentFolder(inventory, boxIn(personalRootId)))
        assertTrue(isWritableUnpackParentFolder(inventory, boxIn(personalObjectsId)))
        assertTrue(isWritableUnpackParentFolder(inventory, boxIn(personalReceivedId)))

        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(libraryRootId)))
        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(librarySubfolderId)))
        assertFalse(
            "Library-owned item with unindexed parent must not be treated as writable",
            isWritableUnpackParentFolder(inventory, boxIn(UUID.randomUUID(), ownerId = libraryOwnerId)),
        )
        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(cofId)))
        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(cofSubfolderId)))
        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(trashId)))
        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(trashSubfolderId)))
        assertFalse(isWritableUnpackParentFolder(inventory, boxIn(UUID(0L, 0L))))

        // Fallback safety: if preferred fallback accidentally points to a Library folder, resolve personal Received Items.
        assertEquals(
            personalReceivedId,
            resolvePersonalUnpackFallbackFolderId(inventory, librarySubfolderId),
        )
        assertEquals(
            personalObjectsId,
            resolvePersonalUnpackFallbackFolderId(inventory, personalObjectsId),
        )
    }

    @Test
    fun unpackBoxItemRoutesLibraryAndCofBoxesToPersonalFallbackFolder() = runTest {
        val personalRootId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val personalReceivedId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa50")
        val cofId = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaa46")
        val libraryRootId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
        val libraryObjectsId = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbb06")

        val inventory = InventoryState(
            rootId = personalRootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                personalRootId to InventoryFolder(personalRootId, null, "My Inventory", 8, 0),
                personalReceivedId to InventoryFolder(personalReceivedId, personalRootId, "Received Items", 50, 0),
                cofId to InventoryFolder(cofId, personalRootId, "Current Outfit", 46, 0),
                libraryRootId to InventoryFolder(libraryRootId, null, "Library", -1, 0),
                libraryObjectsId to InventoryFolder(libraryObjectsId, libraryRootId, "Objects", 6, 0),
            ),
        )

        for ((label, boxParentId, expectedCreateParentId) in listOf(
            Triple("Library Box", libraryObjectsId, personalReceivedId),
            Triple("COF Box", cofId, personalReceivedId),
            Triple("Personal Box", personalRootId, personalRootId),
        )) {
            val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = personalReceivedId)
            gateway.onIsWritableUnpackParent = { candidate -> isWritableUnpackParentFolder(inventory, candidate) }
            val rezzedFullId = UUID.randomUUID()
            val rezzedObj = SimObject(
                localId = 800L,
                fullId = rezzedFullId,
                ownerId = selfId,
                position = Vec3(128f, 128f, 30f),
            )
            gateway.onRez = {
                gateway.sceneObjects += rezzedObj
                gateway.props[rezzedFullId] = ObjectPropertiesInfo(
                    objectId = rezzedFullId,
                    name = label,
                    ownerId = selfId,
                )
                gateway.taskStates[rezzedFullId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 2))
                Vec3(128f, 128f, 30f)
            }
            gateway.onCreateFolder = { parentId, _ ->
                if (inventory.isLibraryFolder(parentId) || inventory.isCurrentOutfitFolder(parentId)) {
                    throw IllegalArgumentException("Cannot create folder in read-only parent")
                }
                destFolderId
            }
            gateway.onFetchFolder = { folderId, _ ->
                val _ = gateway.addFolderItem(folderId)
                val _ = gateway.addFolderItem(folderId)
            }

            val coordinator = BoxUnpackCoordinator(
                scope = this,
                gateway = gateway,
                timing = testTiming(),
            )

            val boxItem = sampleBoxItem(label).copy(parentId = boxParentId)
            coordinator.unpackBoxItem(boxItem)
            advanceUntilIdle()

            assertEquals(
                "Expected destination parent for $label",
                listOf(expectedCreateParentId to label),
                gateway.createFolderCalls,
            )
            assertEquals("Expected box returned via takeObject for $label", listOf(800L), gateway.takeCalls)
            assertTrue(
                "Expected Done state for $label, got ${coordinator.unpackProgress.value}",
                coordinator.unpackProgress.value is UnpackProgressState.Done,
            )
        }
    }

    @Test
    fun loadTaskInventoryCapturesLateFullIdFromSceneSnapshotDuringPolling() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val lateFullId = UUID.randomUUID()
        val initialObj = SimObject(
            localId = 900L,
            fullId = null,
            ownerId = selfId,
            position = Vec3(128f, 128f, 30f),
        )
        gateway.sceneObjects += initialObj
        gateway.onCreateFolder = { _, _ -> destFolderId }
        gateway.onFetchFolder = { folderId, _ ->
            val _ = gateway.addFolderItem(folderId)
            val _ = gateway.addFolderItem(folderId)
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackRezzedObject(initialObj, displayName = "Late UUID Box")
        // Advance past the first poll attempt while fullId is still null.
        advanceTimeBy(150L)
        assertTrue(coordinator.isBusy())

        // Populate fullId in sceneSnapshot and task inventory before the next poll attempt.
        gateway.sceneObjects.clear()
        gateway.sceneObjects += initialObj.copy(fullId = lateFullId)
        gateway.taskStates[lateFullId] = TaskInventoryLoadState.Loaded(sampleTaskItems(count = 2))

        advanceUntilIdle()

        val state = coordinator.unpackProgress.value
        assertTrue("Expected Done state after late fullId arrival, got $state", state is UnpackProgressState.Done)
        assertEquals(2, gateway.copyCalls.size)
        assertTrue("Must never take already-rezzed world object", gateway.takeCalls.isEmpty())
    }

    @Test
    fun resetAfterRezCallsTakeObjectOnceWhenConnected() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val rezzedFullId = UUID.randomUUID()
        val rezzedObj = SimObject(
            localId = 901L,
            fullId = rezzedFullId,
            ownerId = selfId,
            position = Vec3(128f, 128f, 30f),
        )
        gateway.onRez = {
            gateway.sceneObjects += rezzedObj
            gateway.props[rezzedFullId] = ObjectPropertiesInfo(
                objectId = rezzedFullId,
                name = "Cancelled Box",
                ownerId = selfId,
            )
            // Leave task inventory loading so the coroutine suspends inside loadTaskInventory.
            gateway.taskStates[rezzedFullId] = TaskInventoryLoadState.Loading
            Vec3(128f, 128f, 30f)
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem("Cancelled Box"))
        // Advance past the first rez poll (100ms) so targetObj is matched and task inventory polling begins.
        advanceTimeBy(150L)
        assertTrue(coordinator.isBusy())
        assertTrue(gateway.takeCalls.isEmpty())

        coordinator.reset()
        advanceUntilIdle()

        assertEquals(
            "Cancelling post-rez unpack while connected must return the box once via takeObject",
            listOf(901L),
            gateway.takeCalls,
        )
        assertEquals(UnpackProgressState.Idle, coordinator.unpackProgress.value)
        assertFalse(coordinator.isBusy())
    }

    @Test
    fun resetAfterRezSkipsTakeObjectWhenDisconnected() = runTest {
        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        val rezzedFullId = UUID.randomUUID()
        val rezzedObj = SimObject(
            localId = 902L,
            fullId = rezzedFullId,
            ownerId = selfId,
            position = Vec3(128f, 128f, 30f),
        )
        gateway.onRez = {
            gateway.sceneObjects += rezzedObj
            gateway.props[rezzedFullId] = ObjectPropertiesInfo(
                objectId = rezzedFullId,
                name = "Disconnected Box",
                ownerId = selfId,
            )
            gateway.taskStates[rezzedFullId] = TaskInventoryLoadState.Loading
            Vec3(128f, 128f, 30f)
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(sampleBoxItem("Disconnected Box"))
        advanceTimeBy(150L)
        assertTrue(coordinator.isBusy())

        gateway.connected = false
        coordinator.reset()
        advanceUntilIdle()

        assertTrue(
            "Cancelling post-rez unpack after disconnect must skip takeObject",
            gateway.takeCalls.isEmpty(),
        )
        assertEquals(UnpackProgressState.Idle, coordinator.unpackProgress.value)
    }

    @Test
    fun unpackBoxItemRezTimeoutRefreshesResolvedAtLinkTargetParentFolder() = runTest {
        val linkFolderId = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val targetFolderId = UUID.fromString("66666666-6666-4666-8666-666666666666")
        val targetItemId = UUID.randomUUID()
        val targetItem = InventoryItem(
            id = targetItemId,
            parentId = targetFolderId,
            name = "No-Copy Linked Box",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = 0x00082000L, // no-copy
        )
        val linkItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = linkFolderId,
            name = "No-Copy Linked Box",
            assetType = 24, // AT_LINK
            invType = 6,
            description = "",
            assetId = targetItemId,
            ownerMask = InventoryItem.PERM_COPY,
        )

        val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
        gateway.onResolveInventoryItem = { candidate ->
            if (candidate.id == linkItem.id) targetItem else candidate
        }

        val coordinator = BoxUnpackCoordinator(
            scope = this,
            gateway = gateway,
            timing = testTiming(),
        )

        coordinator.unpackBoxItem(linkItem)
        advanceUntilIdle()

        assertEquals(
            "Must force-refresh the resolved target's parent folder rather than the link's parent folder",
            listOf(targetFolderId to true),
            gateway.fetchHistory,
        )
        val state = coordinator.unpackProgress.value
        assertTrue("Expected Error state, got $state", state is UnpackProgressState.Error)
    }

    @Test
    fun unpackBoxItemRezTimeoutSkipsFolderRefreshForUnresolvedAtLinkOrZeroParent() = runTest {
        val linkFolderId = UUID.fromString("77777777-7777-4777-8777-777777777777")
        val unresolvedLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = linkFolderId,
            name = "Unresolved Link Box",
            assetType = 24, // AT_LINK
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = 0x00082000L,
        )
        val zeroParentTarget = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID(0L, 0L),
            name = "Zero Parent Box",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = 0x00082000L,
        )

        for (candidate in listOf(unresolvedLink, zeroParentTarget)) {
            val gateway = FakeBoxUnpackGateway(selfUuid = selfId, receivedFolder = receivedFolderId)
            val coordinator = BoxUnpackCoordinator(
                scope = this,
                gateway = gateway,
                timing = testTiming(),
            )

            coordinator.unpackBoxItem(candidate)
            advanceUntilIdle()

            assertTrue(
                "Must skip fetchInventoryFolder for ${candidate.name}",
                gateway.fetchHistory.isEmpty(),
            )
            assertTrue(coordinator.unpackProgress.value is UnpackProgressState.Error)
        }
    }
}
