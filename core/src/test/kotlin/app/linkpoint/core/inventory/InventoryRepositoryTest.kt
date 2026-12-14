package app.linkpoint.core.inventory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class InventoryRepositoryTest {

    private lateinit var udpDataSource: UdpInventoryDataSource

    @Before
    fun setUp() {
        udpDataSource = UdpInventoryDataSource()
    }

    @Test
    fun testPrimaryAisPathUsedWhenAvailable() = runBlocking {
        val mockAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = "ais-copied-$folderId"
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = "ais-moved-$folderId"
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = "ais-created-$name"
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = "ais-posted"
        }

        val repository = InventoryRepository(mockAis, udpDataSource)

        try {
            repository.copyCategory("folder-1", "folder-2")
            fail("copyCategory must be rejected without tripping AISv3")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(501, e.statusCode)
        }
        assertFalse(repository.isAisDisabled)

        val moveResult = repository.moveCategory("folder-1", "folder-2")
        assertEquals("ais-moved-folder-1", moveResult)

        val createResult = repository.createFolder("folder-1", "Subfolder", 0)
        assertEquals("ais-created-Subfolder", createResult)

        assertTrue(repository.deleteFolder("folder-1"))
        assertTrue(repository.deleteItem("item-1"))

        assertTrue(udpDataSource.operationLog.isEmpty())
    }

    @Test
    fun testFallbackToUdpWhenAisClientIsNull() = runBlocking {
        val repository = InventoryRepository(null, udpDataSource)

        try {
            repository.copyCategory("folder-1", "folder-2")
            fail("Folder copy must not be emulated as a move over UDP.")
        } catch (_: AisCapabilityUnavailableException) {
            // UDP has no single-message folder-copy operation.
        }
        assertTrue("A rejected folder copy must not enqueue a move", udpDataSource.operationLog.isEmpty())

        val moveResult = repository.moveCategory("folder-1", "folder-2")
        assertEquals("folder-1", moveResult)

        val createResult = repository.createFolder("folder-1", "NewDir", -1)
        assertEquals("udp-folder-NewDir-folder-1", createResult)

        assertTrue(repository.deleteFolder("folder-1"))
        assertTrue(repository.deleteItem("item-1"))

        assertEquals(5, udpDataSource.operationLog.size)
        assertTrue(udpDataSource.operationLog[0].contains("MoveInventoryFolder"))
        assertTrue(udpDataSource.operationLog[2].contains("PurgeInventoryDescendents"))
        assertTrue(udpDataSource.operationLog[3].contains("RemoveInventoryFolder"))
    }

    @Test
    fun testFallbackToUdpWhenAisCapabilityUnavailableExceptionOccurs() = runBlocking {
        val mockAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = throw AisCapabilityUnavailableException(405, "Method Not Allowed")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = throw AisCapabilityUnavailableException(501, "Not Implemented")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = throw AisCapabilityUnavailableException(405, "Method Not Allowed")
            override suspend fun deleteFolder(folderId: String): Boolean = throw AisCapabilityUnavailableException(405, "Method Not Allowed")
            override suspend fun deleteItem(itemId: String): Boolean = throw AisCapabilityUnavailableException(405, "Method Not Allowed")
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = "ais-posted"
        }

        val repository = InventoryRepository(mockAis, udpDataSource)

        try {
            repository.copyCategory("folder-1", "folder-2")
            fail("Folder copy must not be emulated as a move over UDP.")
        } catch (_: AisCapabilityUnavailableException) {
            // UDP has no single-message folder-copy operation.
        }
        assertTrue("A rejected folder copy must not enqueue a move", udpDataSource.operationLog.isEmpty())

        val moveResult = repository.moveCategory("folder-1", "folder-2")
        assertEquals("folder-1", moveResult)

        val createResult = repository.createFolder("folder-1", "NewDir", -1)
        assertEquals("udp-folder-NewDir-folder-1", createResult)

        assertTrue(repository.deleteFolder("folder-1"))
        assertTrue(repository.deleteItem("item-1"))

        assertEquals(5, udpDataSource.operationLog.size)
        assertTrue(udpDataSource.operationLog[0].contains("MoveInventoryFolder"))
        assertTrue(udpDataSource.operationLog[1].contains("CreateInventoryFolder"))
        assertTrue(udpDataSource.operationLog[2].contains("PurgeInventoryDescendents"))
        assertTrue(udpDataSource.operationLog[3].contains("RemoveInventoryFolder"))
        assertTrue(udpDataSource.operationLog[4].contains("RemoveInventoryItem"))
    }

    @Test
    fun testRenameMoveItemAndPurgeFallbackAndPacketSender() = runBlocking {
        val sentPackets = mutableListOf<String>()
        val sender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) {
                sentPackets += "createFolder:$folderId:$parentId:$name:$folderType"
            }
            override fun updateFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) {
                sentPackets += "updateFolder:$folderId:$parentId:$name:$folderType"
            }
            override fun moveFolder(folderId: java.util.UUID, targetFolderId: java.util.UUID) {
                sentPackets += "moveFolder:$folderId:$targetFolderId"
            }
            override fun removeFolder(folderId: java.util.UUID) {
                sentPackets += "removeFolder:$folderId"
            }
            override fun purgeFolder(folderId: java.util.UUID) {
                sentPackets += "purgeFolder:$folderId"
            }
            override fun moveItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String) {
                sentPackets += "moveItem:$itemId:$targetFolderId:$newName"
            }
            override suspend fun copyItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String): String {
                sentPackets += "copyItem:$itemId:$targetFolderId:$newName"
                return "00000000-0000-4000-8000-000000000099"
            }
            override fun removeItem(itemId: java.util.UUID) {
                sentPackets += "removeItem:$itemId"
            }
        }
        val fixedNewId = java.util.UUID.fromString("00000000-0000-4000-8000-000000000099")
        val parentUuid = "00000000-0000-4000-8000-000000000001"
        val folderUuid = "00000000-0000-4000-8000-000000000002"
        val trashUuid = "00000000-0000-4000-8000-00000000000e"
        val itemUuid = "10000000-0000-4000-8000-000000000001"

        val liveUdp = UdpInventoryDataSource(packetSender = sender, folderIdGenerator = { fixedNewId })
        // Default AisOperations throws 501 for renameFolder/renameItem/moveItem/copyItem/purgeFolder, testing automatic fallback!
        val partialAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = throw AisHttpException(405, "Method Not Allowed")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }

        val repository = InventoryRepository(partialAis, liveUdp)
        assertEquals(fixedNewId.toString(), repository.createFolder(parentUuid, "Landmarks 2", -1))
        assertEquals(folderUuid, repository.renameFolder(folderUuid, parentUuid, "Renamed Dir", -1))
        assertEquals(itemUuid, repository.renameItem(itemUuid, folderUuid, "Renamed Note"))
        assertEquals(itemUuid, repository.moveItem(itemUuid, trashUuid))
        assertEquals(fixedNewId.toString(), repository.copyItem(itemUuid, parentUuid, "Copied Note"))
        assertTrue(repository.purgeFolder(trashUuid))
        assertTrue(InventoryRepository(null, liveUdp).deleteFolder(folderUuid))

        assertEquals(
            listOf(
                "createFolder:$fixedNewId:$parentUuid:Landmarks 2:-1",
                "updateFolder:$folderUuid:$parentUuid:Renamed Dir:-1",
                "moveItem:$itemUuid:$folderUuid:Renamed Note",
                "moveItem:$itemUuid:$trashUuid:",
                "copyItem:$itemUuid:$parentUuid:Copied Note",
                "purgeFolder:$trashUuid",
                "purgeFolder:$folderUuid",
                "removeFolder:$folderUuid",
            ),
            sentPackets,
        )
    }

    @Test
    fun invalidUdpInventoryIdsFailInsteadOfSilentlySkippingThePacket() = runBlocking {
        val sender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun updateFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun moveFolder(folderId: java.util.UUID, targetFolderId: java.util.UUID) = Unit
            override fun removeFolder(folderId: java.util.UUID) = Unit
            override fun purgeFolder(folderId: java.util.UUID) = Unit
            override fun moveItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String) = Unit
            override fun removeItem(itemId: java.util.UUID) = Unit
        }
        val repository = InventoryRepository(null, UdpInventoryDataSource(packetSender = sender))

        try {
            repository.moveCategory("not-a-uuid", "00000000-0000-4000-8000-000000000001")
            fail("Invalid inventory IDs must not be reported as successful moves.")
        } catch (_: IllegalArgumentException) {
            // The request is rejected before a UDP packet can be sent.
        }
    }

    @Test
    fun testServiceFaultsTripCircuitBreakerAfterConsecutiveFailuresAndRecoverAfterCooldown() = runBlocking {
        val serviceFaultTriggers = listOf<Pair<String, () -> Nothing>>(
            "HTTP 500" to { throw AisHttpException(500, "Internal Server Error") },
            "HTTP 503" to { throw AisHttpException(503, "Service Unavailable") },
            "IOException" to { throw java.io.IOException("Connection reset") },
        )

        for ((label, failure) in serviceFaultTriggers) {
            var nowMs = 1_000L
            var aisCalls = 0
            var shouldFail = true
            val udp = UdpInventoryDataSource()
            val ais = object : AisOperations {
                override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
                override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                    aisCalls++
                    if (shouldFail) failure()
                    return "ais-moved-$folderId"
                }
                override suspend fun createFolder(parentId: String, name: String, folderType: Int): String {
                    aisCalls++
                    if (shouldFail) failure()
                    return "ais-created-$name"
                }
                override suspend fun deleteFolder(folderId: String): Boolean = true
                override suspend fun deleteItem(itemId: String): Boolean {
                    aisCalls++
                    if (shouldFail) failure()
                    return true
                }
                override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
            }
            val repository = InventoryRepository(
                aisClient = ais,
                udpDataSource = udp,
                failureThreshold = 3,
                cooldownMs = 10_000L,
                clockMs = { nowMs },
            )

            // Consecutive faults up to threshold fall back to UDP and open the breaker on the 3rd fault.
            assertEquals("folder-1", repository.moveCategory("folder-1", "folder-2"))
            assertFalse("$label must not open breaker after 1 fault", repository.isAisDisabled)
            assertEquals("folder-1", repository.moveCategory("folder-1", "folder-2"))
            assertFalse("$label must not open breaker after 2 faults", repository.isAisDisabled)
            assertEquals("folder-1", repository.moveCategory("folder-1", "folder-2"))
            assertTrue("$label must open breaker after 3 consecutive faults", repository.isAisDisabled)
            assertEquals(3, aisCalls)
            assertEquals(3, udp.operationLog.size)

            // During cooldown, calls bypass AIS completely and go straight to UDP.
            nowMs += 5_000L
            assertEquals("udp-folder-Sub-folder-1", repository.createFolder("folder-1", "Sub", -1))
            assertEquals("$label circuit breaker must prevent AIS calls during cooldown", 3, aisCalls)
            assertEquals(4, udp.operationLog.size)

            // After cooldown expires, AIS is probed automatically and recovers on success.
            nowMs += 5_000L
            assertFalse("$label cooldown expired so isAisDisabled should be false", repository.isAisDisabled)
            shouldFail = false
            assertEquals("ais-created-Recovered", repository.createFolder("folder-1", "Recovered", -1))
            assertEquals("$label should probe AIS after cooldown", 4, aisCalls)
            assertFalse(repository.isAisDisabled)
            assertEquals(4, udp.operationLog.size)

            // Resetting the circuit breaker immediately clears an open breaker (e.g. region crossing).
            shouldFail = true
            repeat(3) { repository.moveCategory("folder-1", "folder-2") }
            assertTrue(repository.isAisDisabled)
            repository.resetAisFallback()
            assertFalse(repository.isAisDisabled)
            shouldFail = false
            assertEquals("ais-moved-folder-1", repository.moveCategory("folder-1", "folder-2"))
        }
    }

    @Test
    fun testCopyItemRoutesDirectlyToUdpWithoutCallingAisOrDisablingIt() = runBlocking {
        var aisCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                aisCalls++
                return "ais-moved-$folderId"
            }
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = throw AssertionError("InventoryRepository.copyItem must route directly to UDP without calling AIS")
        }
        val mutatedFolders = mutableListOf<String>()
        val repository = InventoryRepository(ais, udpDataSource, onUdpFolderMutated = { mutatedFolders += it })

        val copiedId = repository.copyItem("item-42", "folder-target", "Jacket Copy")
        assertNull("UDP copyItem without packetSender must return null instead of fabricating an ID", copiedId)
        assertEquals(listOf("folder-target"), mutatedFolders)
        assertEquals(1, udpDataSource.operationLog.size)
        assertTrue(udpDataSource.operationLog.single().contains("UDP:CopyInventoryItem"))
        assertFalse(repository.isAisDisabled)

        // Subsequent mutations still use AISv3.
        assertEquals("ais-moved-folder-1", repository.moveCategory("folder-1", "folder-2"))
        assertEquals(1, aisCalls)
        assertEquals(1, udpDataSource.operationLog.size)
    }

    @Test
    fun testDeleteItemsWithVersionsPropagates401And403WithoutUdpFallback() = runBlocking {
        for (authStatus in listOf(401, 403)) {
            val localUdp = UdpInventoryDataSource()
            val ais = object : AisOperations {
                override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
                override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
                override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
                override suspend fun deleteFolder(folderId: String): Boolean = true
                override suspend fun deleteItem(itemId: String): Boolean = throw AisHttpException(authStatus, "HTTP $authStatus")
                override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
            }

            val repository = InventoryRepository(ais, localUdp)
            try {
                repository.deleteItemsWithVersions(listOf("item-1", "item-2"))
                fail("Expected HTTP $authStatus to propagate")
            } catch (e: AisHttpException) {
                assertEquals(authStatus, e.statusCode)
            }
            assertTrue("HTTP $authStatus must not fall back to UDP", localUdp.operationLog.isEmpty())
            assertFalse(repository.isAisDisabled)
        }
    }

    @Test
    fun testDeleteItemsWithVersionsIsolatesPerItemIoFailureAndPreservesCategoryVersions() = runBlocking {
        val udp = UdpInventoryDataSource()
        val mutatedFolders = mutableListOf<String>()
        val partialAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = deleteItemWithVersions(itemId).value
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> = when (itemId) {
                "item-1" -> AisMutationResult(
                    value = true,
                    categoryVersions = mapOf("cof" to 11, "extra" to 4),
                    usedAis = true,
                )

                "item-2" -> throw java.io.IOException("Connection reset")

                "item-3" -> AisMutationResult(
                    value = true,
                    categoryVersions = mapOf("cof" to 12),
                    usedAis = true,
                )

                else -> AisMutationResult(value = true, categoryVersions = emptyMap(), usedAis = true)
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }

        val repository = InventoryRepository(
            aisClient = partialAis,
            udpDataSource = udp,
            onUdpFolderMutated = { mutatedFolders += it },
        )
        val result = repository.deleteItemsWithVersions(
            itemIds = listOf("item-1", "item-2", "item-3"),
            maxConcurrency = 3,
            parentFolderId = "cof",
        )

        assertEquals("all 3 deletes should complete", listOf(true, true, true), result.value)
        assertEquals(
            "UDP delete must run only for failed item-2",
            listOf("UDP:RemoveInventoryItem(itemId=item-2)"),
            udp.operationLog,
        )
        assertEquals(
            "updatedCategoryVersions from items 1 and 3 must be preserved",
            mapOf("cof" to 12, "extra" to 4),
            result.updatedCategoryVersions,
        )
        assertFalse("transient per-item failure must keep AIS enabled", repository.isAisDisabled)
        assertEquals(listOf("cof"), mutatedFolders)
    }

    @Test
    fun testDeleteItemsRunsWithBoundedConcurrencyAndFallsBackSequentiallyToUdp() = runBlocking {
        val active = java.util.concurrent.atomic.AtomicInteger(0)
        val peak = java.util.concurrent.atomic.AtomicInteger(0)
        val deleted = java.util.concurrent.CopyOnWriteArrayList<String>()
        val concurrentAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean {
                val now = active.incrementAndGet()
                peak.accumulateAndGet(now) { prev, next -> maxOf(prev, next) }
                kotlinx.coroutines.delay(25)
                deleted += itemId
                active.decrementAndGet()
                return true
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }

        val itemIds = (1..18).map { "item-$it" }
        val repo = InventoryRepository(concurrentAis, udpDataSource)
        val results = repo.deleteItems(itemIds, maxConcurrency = 6)

        assertEquals(List(18) { true }, results)
        assertEquals(itemIds.toSet(), deleted.toSet())
        assertTrue("Expected concurrent AIS deletes (peak=${peak.get()})", peak.get() > 1)
        assertTrue("Expected peak concurrency <= 6 (peak=${peak.get()})", peak.get() <= 6)
        assertTrue(udpDataSource.operationLog.isEmpty())

        // HTTP 405 fallback must invoke UdpInventoryDataSource.deleteItem sequentially in order
        val failingAis = object : AisOperations by concurrentAis {
            override suspend fun deleteItem(itemId: String): Boolean = throw AisCapabilityUnavailableException(405, "Method Not Allowed")
        }
        val fallbackRepo = InventoryRepository(failingAis, udpDataSource)
        val fallbackIds = listOf("u-1", "u-2", "u-3", "u-4")
        assertEquals(List(4) { true }, fallbackRepo.deleteItems(fallbackIds, maxConcurrency = 6))
        assertEquals(
            fallbackIds.map { "UDP:RemoveInventoryItem(itemId=$it)" },
            udpDataSource.operationLog,
        )
    }

    @Test
    fun testCreateLinksBatchesOnAisAndFallsBackSequentiallyToUdp() = runBlocking {
        var aisBatchCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> {
                aisBatchCalls++
                return links.map { "ais-link-${it.targetId}" }
            }
        }

        val requests = listOf(
            AisLinkRequest(targetId = "t-1", assetType = 24, invType = 18, name = "Jacket"),
            AisLinkRequest(targetId = "t-2", assetType = 24, invType = 6, name = "Boots"),
            AisLinkRequest(targetId = "t-3", assetType = 25, invType = 8, name = "Outfit"),
        )
        val repo = InventoryRepository(ais, udpDataSource)
        assertEquals(listOf("ais-link-t-1", "ais-link-t-2", "ais-link-t-3"), repo.createLinks("cof-1", requests))
        assertEquals(1, aisBatchCalls)
        assertTrue(udpDataSource.operationLog.isEmpty())

        // Default AisOperations.createLinks throws 501 -> falls back sequentially to UDP linkItem (returning null without sender)
        val defaultAis = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }
        val fallbackRepo = InventoryRepository(defaultAis, udpDataSource)
        assertEquals(listOf<String?>(null, null, null), fallbackRepo.createLinks("cof-1", requests))
        assertEquals(3, udpDataSource.operationLog.size)
        assertTrue(udpDataSource.operationLog[0].contains("targetId=t-1"))
        assertTrue(udpDataSource.operationLog[1].contains("targetId=t-2"))
        assertTrue(udpDataSource.operationLog[2].contains("targetId=t-3"))
    }

    @Test
    fun testHttp415FallsBackPerOperationWhileHttp400PropagatesWithoutFallback() = runBlocking {
        // HTTP 415 falls back to UDP per operation without opening the global circuit breaker
        val udp415 = UdpInventoryDataSource()
        val ais415 = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun renameFolder(folderId: String, newName: String): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun renameItem(itemId: String, newName: String): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String = throw AisHttpException(415, "HTTP 415")
            override suspend fun deleteFolder(folderId: String): Boolean = throw AisHttpException(415, "HTTP 415")
            override suspend fun deleteItem(itemId: String): Boolean = throw AisHttpException(415, "HTTP 415")
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = throw AisHttpException(415, "HTTP 415")
        }

        val repo415 = InventoryRepository(ais415, udp415)
        assertEquals("udp-folder-Fallback-folder-1", repo415.createFolder("folder-1", "Fallback", -1))
        assertEquals("folder-1", repo415.moveCategory("folder-1", "folder-2"))
        assertEquals("folder-1", repo415.renameFolder("folder-1", "root", "Renamed", -1))
        assertEquals("item-1", repo415.moveItem("item-1", "folder-2", "Moved"))
        assertNull(repo415.createLink("cof-1", "target-1", name = "Link"))
        assertEquals(5, udp415.operationLog.size)
        assertFalse(repo415.isAisDisabled)

        // HTTP 400 is a resource error and never falls back to UDP or opens the circuit breaker
        val udp400 = UdpInventoryDataSource()
        val ais400 = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = throw AisHttpException(400, "HTTP 400")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = throw AisHttpException(400, "HTTP 400")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = throw AisHttpException(400, "HTTP 400")
            override suspend fun deleteFolder(folderId: String): Boolean = throw AisHttpException(400, "HTTP 400")
            override suspend fun deleteItem(itemId: String): Boolean = throw AisHttpException(400, "HTTP 400")
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = throw AisHttpException(400, "HTTP 400")
        }
        val repo400 = InventoryRepository(ais400, udp400)
        try {
            repo400.createFolder("folder-1", "Bad", -1)
            fail("Expected HTTP 400 to propagate")
        } catch (e: AisHttpException) {
            assertEquals(400, e.statusCode)
        }
        assertFalse(repo400.isAisDisabled)
        assertTrue(udp400.operationLog.isEmpty())
    }

    @Test
    fun testNonFallbackAuthErrorsPropagateWithoutTrippingCircuitBreaker() = runBlocking {
        for (status in listOf(401, 403)) {
            var aisCalls = 0
            val localUdp = UdpInventoryDataSource()
            val failingAis = object : AisOperations {
                override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
                override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                    aisCalls++
                    throw AisHttpException(status, "HTTP $status")
                }
                override suspend fun createFolder(parentId: String, name: String, folderType: Int): String {
                    aisCalls++
                    throw AisHttpException(status, "HTTP $status")
                }
                override suspend fun deleteFolder(folderId: String): Boolean = true
                override suspend fun deleteItem(itemId: String): Boolean = true
                override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
            }

            val repository = InventoryRepository(failingAis, localUdp)
            try {
                repository.createFolder("folder-1", "Blocked", -1)
                fail("Expected HTTP $status to propagate")
            } catch (e: AisHttpException) {
                assertEquals(status, e.statusCode)
            }
            try {
                repository.moveCategory("folder-1", "folder-2")
                fail("Expected HTTP $status to propagate")
            } catch (e: AisHttpException) {
                assertEquals(status, e.statusCode)
            }
            assertFalse("HTTP $status must not trip the per-region AIS circuit breaker", repository.isAisDisabled)
            assertTrue("HTTP $status must not fall back to UDP", localUdp.operationLog.isEmpty())
            assertEquals(2, aisCalls)
        }
    }

    @Test
    fun testAisClientCopyCategoryNeverEmulatesUdpMove() = runBlocking {
        val aisClient = AisClient(
            OkHttpAisTransport { _, _, _, _ -> throw AssertionError("copyCategory must not hit transport") },
            "http://grid.example/ais",
        )
        val repository = InventoryRepository(aisClient, udpDataSource)
        try {
            repository.copyCategory("folder-1", "folder-2")
            fail("Expected AisCapabilityUnavailableException")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(501, e.statusCode)
        }
        assertTrue(udpDataSource.operationLog.isEmpty())
    }

    @Test
    fun createLinkNeverFallsBackToTargetIdOverUdpOrAis() = runBlocking {
        val folderUuid = "00000000-0000-4000-8000-000000000010"
        val targetUuid = "10000000-0000-4000-8000-000000000020"
        val serverLinkUuid = "20000000-0000-4000-8000-000000000030"

        // 1. UDP without packetSender returns null instead of targetUuid.
        val noSenderRepo = InventoryRepository(null, UdpInventoryDataSource(packetSender = null))
        assertNull(noSenderRepo.createLink(folderUuid, targetUuid, name = "Jacket"))

        // 2. UDP packetSender returning null, targetUuid, or folderUuid is rejected as null; distinct link UUID succeeds.
        val senderResults = mutableListOf<String?>(null, targetUuid, folderUuid, serverLinkUuid)
        val sender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun updateFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun moveFolder(folderId: java.util.UUID, targetFolderId: java.util.UUID) = Unit
            override fun removeFolder(folderId: java.util.UUID) = Unit
            override fun purgeFolder(folderId: java.util.UUID) = Unit
            override fun moveItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String) = Unit
            override fun removeItem(itemId: java.util.UUID) = Unit
            override suspend fun linkItem(
                folderId: java.util.UUID,
                targetId: java.util.UUID,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String? = senderResults.removeAt(0)
        }
        val udpRepo = InventoryRepository(null, UdpInventoryDataSource(packetSender = sender))
        assertNull(udpRepo.createLink(folderUuid, targetUuid, name = "Jacket"))
        assertNull(udpRepo.createLink(folderUuid, targetUuid, name = "Jacket"))
        assertNull(udpRepo.createLink(folderUuid, targetUuid, name = "Jacket"))
        assertEquals(serverLinkUuid, udpRepo.createLink(folderUuid, targetUuid, name = "Jacket"))

        // 3. AIS response omitting link ID throws AisHttpException rather than falling back to targetUuid.
        val aisClient = AisClient(
            OkHttpAisTransport { _, _, _, _ -> AisHttpResponse(200, "{}") },
            "http://grid.example/ais",
        )
        val aisRepo = InventoryRepository(aisClient, UdpInventoryDataSource(packetSender = sender))
        try {
            aisRepo.createLink(folderUuid, targetUuid, name = "Jacket")
            fail("Expected AisHttpException when AIS omits link ID")
        } catch (e: AisHttpException) {
            assertEquals(200, e.statusCode)
        }
    }

    @Test
    fun createLinkReturnsNullForUdpAndRejectsEchoedAisLinkIdsWhileReturningDistinctLinkId() = runBlocking {
        val cofUuid = "00000000-0000-4000-8000-000000000046"
        val targetUuid = "10000000-0000-4000-8000-000000000099"
        val serverLinkUuid = "30000000-0000-4000-8000-000000000099"
        val sentLinks = mutableListOf<Triple<java.util.UUID, java.util.UUID, String>>()

        val sender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun updateFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun moveFolder(folderId: java.util.UUID, targetFolderId: java.util.UUID) = Unit
            override fun removeFolder(folderId: java.util.UUID) = Unit
            override fun purgeFolder(folderId: java.util.UUID) = Unit
            override fun moveItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String) = Unit
            override fun removeItem(itemId: java.util.UUID) = Unit
            override suspend fun linkItem(
                folderId: java.util.UUID,
                targetId: java.util.UUID,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String? {
                sentLinks += Triple(folderId, targetId, name)
                return null
            }
        }
        val liveUdp = UdpInventoryDataSource(packetSender = sender)
        val udpRepo = InventoryRepository(null, liveUdp)

        val udpLinkId = udpRepo.createLink(
            folderId = cofUuid,
            targetId = targetUuid,
            name = "Leather Jacket",
        )
        assertNull("UDP LinkInventoryItem must return null instead of targetId", udpLinkId)
        assertEquals(1, sentLinks.size)
        assertEquals(java.util.UUID.fromString(cofUuid), sentLinks[0].first)
        assertEquals(java.util.UUID.fromString(targetUuid), sentLinks[0].second)
        assertEquals("Leather Jacket", sentLinks[0].third)
        assertTrue(liveUdp.operationLog.single().contains("UDP:LinkInventoryItem"))

        val aisResponses = ArrayDeque(
            listOf(
                AisHttpResponse(201, """{"_embedded":{"links":[{"item_id":"$serverLinkUuid","target_id":"$targetUuid"}]}}"""),
                AisHttpResponse(201, ""),
                AisHttpResponse(201, """{"item_id":"$targetUuid"}"""),
                AisHttpResponse(201, """{"category_id":"$cofUuid"}"""),
            ),
        )
        val aisClient = AisClient(
            OkHttpAisTransport { _, _, _, _ -> aisResponses.removeFirst() },
            "http://grid.example/ais",
        )
        val aisRepo = InventoryRepository(aisClient, liveUdp)

        assertEquals(
            serverLinkUuid,
            aisRepo.createLink(folderId = cofUuid, targetId = targetUuid, name = "Leather Jacket"),
        )
        repeat(3) {
            try {
                aisRepo.createLink(folderId = cofUuid, targetId = targetUuid, name = "Leather Jacket")
                fail("AIS createLink must reject blank, targetId-echo, and folderId-echo responses")
            } catch (e: AisHttpException) {
                assertEquals(201, e.statusCode)
            }
        }
    }

    @Test
    fun copyItemAndCopyCategoryLeaveAisEnabledForSubsequentMutations() = runBlocking {
        var aisCopyItemCalls = 0
        var aisCopyCatCalls = 0
        var aisCreateLinksCalls = 0
        var aisDeleteCalls = 0
        var aisMoveCatCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String {
                aisCopyCatCalls++
                throw AisCapabilityUnavailableException(501, "Not Implemented")
            }
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String {
                aisCopyItemCalls++
                throw AisCapabilityUnavailableException(405, "Method Not Allowed")
            }
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                aisMoveCatCalls++
                return "ais-moved-$folderId"
            }
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = "ais-folder"
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean {
                aisDeleteCalls++
                return true
            }
            override suspend fun createLinksWithVersions(
                folderId: String,
                links: List<AisLinkRequest>,
            ): AisMutationResult<List<String?>> {
                aisCreateLinksCalls++
                return AisMutationResult(links.map { "ais-link-${it.targetId}" }, mapOf(folderId to 7))
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }
        val udpMutatedFolders = mutableListOf<String>()
        val repo = InventoryRepository(ais, udpDataSource, onUdpFolderMutated = { udpMutatedFolders += it })

        // copyItem routes directly to UDP without calling AIS
        val copied = repo.copyItem("item-1", "folder-2", "Copy")
        assertNull(copied)
        assertTrue(udpDataSource.operationLog.contains("UDP:CopyInventoryItem(itemId=item-1, targetFolderId=folder-2, newName=Copy)"))
        assertEquals(0, aisCopyItemCalls)
        assertEquals(listOf("folder-2"), udpMutatedFolders)
        assertFalse(repo.isAisDisabled)

        // copyCategory rejects without calling AIS or tripping fallback state
        try {
            repo.copyCategory("folder-1", "folder-2")
            fail("Expected copyCategory to reject with 501")
        } catch (e: AisCapabilityUnavailableException) {
            assertEquals(501, e.statusCode)
        }
        assertEquals(0, aisCopyCatCalls)
        assertFalse(repo.isAisDisabled)

        // Subsequent AIS mutations stay on AISv3
        val linksRes = repo.createLinksWithVersions("cof-1", listOf(AisLinkRequest("t-1", name = "Shirt")))
        assertEquals(listOf("ais-link-t-1"), linksRes.value)
        assertEquals(mapOf("cof-1" to 7), linksRes.categoryVersions)
        assertEquals(1, aisCreateLinksCalls)

        val delRes = repo.deleteItemsWithVersions(listOf("link-1"), parentFolderId = "cof-1")
        assertEquals(listOf(true), delRes.value)
        assertEquals(1, aisDeleteCalls)

        assertEquals("ais-moved-folder-1", repo.moveCategory("folder-1", "folder-2"))
        assertEquals(1, aisMoveCatCalls)
        assertFalse(repo.isAisDisabled)
    }

    @Test
    fun http404OnDeleteIsIdempotentAndDoesNotCallUdpOrTripBreaker() = runBlocking {
        var aisDeleteCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = "ais-moved-$folderId"
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
                aisDeleteCalls++
                if (itemId == "stale-link") {
                    throw AisHttpException(404, "Not Found")
                }
                return AisMutationResult(value = true, categoryVersions = mapOf("cof-1" to 12), usedAis = true)
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }
        val udpMutated = mutableListOf<String>()
        val repo = InventoryRepository(ais, udpDataSource, onUdpFolderMutated = { udpMutated += it })

        // Single deleteItemWithVersions receiving 404
        val singleRes = repo.deleteItemWithVersions("stale-link", parentFolderId = "cof-1")
        assertTrue(singleRes.value)
        assertTrue(singleRes.usedAis)
        assertTrue(udpDataSource.operationLog.isEmpty())
        assertTrue(udpMutated.isEmpty())
        assertFalse(repo.isAisDisabled)

        // Batch deleteItemsWithVersions with a mix of valid and 404 stale items
        val batchRes = repo.deleteItemsWithVersions(listOf("valid-1", "stale-link", "valid-2"), parentFolderId = "cof-1")
        assertEquals(listOf(true, true, true), batchRes.value)
        assertEquals(mapOf("cof-1" to 12), batchRes.categoryVersions)
        assertTrue(batchRes.usedAis)
        assertTrue(udpDataSource.operationLog.isEmpty())
        assertTrue(udpMutated.isEmpty())
        assertFalse(repo.isAisDisabled)
        assertEquals(4, aisDeleteCalls)
        assertEquals("ais-moved-folder-1", repo.moveCategory("folder-1", "folder-2"))
    }

    @Test
    fun http405And501DisableOnlyAffectedOperationWithoutDisablingOtherEndpoints() = runBlocking {
        var renameCalls = 0
        var moveCalls = 0
        var createLinkCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                moveCalls++
                return "ais-moved-$folderId"
            }
            override suspend fun renameFolder(folderId: String, newName: String): String {
                renameCalls++
                throw AisCapabilityUnavailableException(405, "Method Not Allowed")
            }
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun createLinkWithVersions(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): AisMutationResult<String?> {
                createLinkCalls++
                return AisMutationResult("ais-link-$targetId", mapOf(folderId to 3), usedAis = true)
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }
        val repo = InventoryRepository(ais, udpDataSource)

        // First renameFolder gets 405 -> falls back to UDP and disables only RENAME_FOLDER
        assertEquals("folder-1", repo.renameFolder("folder-1", "root", "New Name"))
        assertEquals(1, renameCalls)
        assertFalse(repo.isAisDisabled)

        // Second renameFolder skips AIS directly
        assertEquals("folder-1", repo.renameFolder("folder-1", "root", "New Name 2"))
        assertEquals(1, renameCalls)
        assertEquals(2, udpDataSource.operationLog.size)

        // Other AIS operations continue using AISv3
        assertEquals("ais-moved-folder-1", repo.moveCategory("folder-1", "folder-2"))
        assertEquals(1, moveCalls)
        assertEquals("ais-link-t-1", repo.createLink("cof-1", "t-1", name = "Hat"))
        assertEquals(1, createLinkCalls)
        assertFalse(repo.isAisDisabled)
    }

    @Test
    fun createLinksWithVersionsResumesOnlyUncommittedChunkOverUdpOnMidBatch503() = runBlocking {
        var chunkCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun createLinksWithVersions(
                folderId: String,
                links: List<AisLinkRequest>,
            ): AisMutationResult<List<String?>> {
                chunkCalls++
                if (chunkCalls == 1) {
                    return AisMutationResult(
                        value = links.map { "ais-link-${it.targetId}" },
                        categoryVersions = mapOf(folderId to 42),
                        usedAis = true,
                    )
                }
                throw AisHttpException(503, "Service Unavailable")
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }

        val udpMutated = mutableListOf<String>()
        val repo = InventoryRepository(ais, udpDataSource, onUdpFolderMutated = { udpMutated += it })
        val requests = (1..75).map { i -> AisLinkRequest(targetId = "target-$i", name = "Item $i") }

        val result = repo.createLinksWithVersions("cof-1", requests)

        assertEquals(2, chunkCalls)
        assertEquals(75, result.value.size)
        // First 50 came from committed AIS chunk 1
        assertEquals((1..50).map { "ais-link-target-$it" }, result.value.subList(0, 50))
        // Remaining 25 came from UDP fallback (null without sender)
        assertEquals(List(25) { null }, result.value.subList(50, 75))
        // Authoritative AIS version from chunk 1 is preserved
        assertEquals(mapOf("cof-1" to 42), result.categoryVersions)
        // Only the 25 uncommitted links were sent over UDP and triggered onUdpFolderMutated
        assertEquals(25, udpDataSource.operationLog.size)
        assertEquals(25, udpMutated.size)
        assertTrue(udpDataSource.operationLog[0].contains("targetId=target-51"))
        assertTrue(udpDataSource.operationLog[24].contains("targetId=target-75"))
    }

    @Test
    fun deleteItemsWithVersionsFallsBackOnlyForSingle503FailureAndPreservesCommittedVersions() = runBlocking {
        val aisDeleted = java.util.concurrent.CopyOnWriteArrayList<String>()
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
                if (itemId == "item-4") {
                    throw AisHttpException(503, "Service Unavailable")
                }
                aisDeleted += itemId
                val ver = itemId.substringAfter("item-").toInt() + 10
                return AisMutationResult(value = true, categoryVersions = mapOf("cof-1" to ver), usedAis = true)
            }
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }

        val udpMutated = mutableListOf<String>()
        val repo = InventoryRepository(ais, udpDataSource, onUdpFolderMutated = { udpMutated += it })
        val itemIds = (1..6).map { "item-$it" }

        val result = repo.deleteItemsWithVersions(itemIds, maxConcurrency = 6, parentFolderId = "cof-1")

        assertEquals(List(6) { true }, result.value)
        assertEquals(setOf("item-1", "item-2", "item-3", "item-5", "item-6"), aisDeleted.toSet())
        // Authoritative max version from committed AIS deletes (item-6 -> 16) is preserved
        assertEquals(mapOf("cof-1" to 16), result.categoryVersions)
        // Only the 1 failed item was replayed over UDP and invoked onUdpFolderMutated
        assertEquals(listOf("UDP:RemoveInventoryItem(itemId=item-4)"), udpDataSource.operationLog)
        assertEquals(listOf("cof-1"), udpMutated)
    }

    @Test
    fun nonConsecutiveServiceFaultsSeparatedBy4xxOr405DoNotTripBreaker() = runBlocking {
        var moveCalls = 0
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                moveCalls++
                throw AisHttpException(503, "Service Unavailable")
            }
            override suspend fun renameFolder(folderId: String, newName: String): String = throw AisHttpException(405, "Method Not Allowed")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = throw AisHttpException(404, "Not Found")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }
        val repo = InventoryRepository(
            aisClient = ais,
            udpDataSource = udpDataSource,
            failureThreshold = 3,
            cooldownMs = 30_000L,
            clockMs = { 1_000L },
        )

        // 2 service faults -> still below threshold (3)
        repo.moveCategory("f1", "t1")
        repo.moveCategory("f2", "t2")
        assertFalse(repo.isAisDisabled)

        // Valid 404 response proves AIS is reachable and resets consecutiveServiceFaults
        try {
            repo.deleteFolder("missing-folder")
            fail("Expected 404 to propagate")
        } catch (e: AisHttpException) {
            assertEquals(404, e.statusCode)
        }
        assertFalse(repo.isAisDisabled)

        // 2 more service faults -> still below threshold because 404 reset the streak
        repo.moveCategory("f3", "t3")
        repo.moveCategory("f4", "t4")
        assertFalse(repo.isAisDisabled)

        // Valid 405 unsupported-operation response also resets consecutiveServiceFaults
        repo.renameFolder("f1", "root", "Renamed")
        assertFalse(repo.isAisDisabled)

        // 2 more service faults -> still below threshold because 405 reset the streak
        repo.moveCategory("f5", "t5")
        repo.moveCategory("f6", "t6")
        assertFalse(repo.isAisDisabled)
        assertEquals(6, moveCalls)

        // 3rd consecutive service fault now opens the breaker
        repo.moveCategory("f7", "t7")
        assertTrue(repo.isAisDisabled)
        assertEquals(7, moveCalls)
    }

    @Test
    fun localNonHttpThrowableDuringProbeDoesNotCloseOpenBreaker() = runBlocking {
        var nowMs = 1_000L
        var moveCalls = 0
        var mode = "503"
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = folderId
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String {
                moveCalls++
                when (mode) {
                    "503" -> throw AisHttpException(503, "Service Unavailable")
                    "local" -> throw IllegalStateException("Local client error")
                    else -> return "ais-moved-$folderId"
                }
            }
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = parentId
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = folderId
        }
        val repo = InventoryRepository(
            aisClient = ais,
            udpDataSource = udpDataSource,
            failureThreshold = 3,
            cooldownMs = 30_000L,
            clockMs = { nowMs },
        )

        // Open breaker with 3 consecutive 503s
        repeat(3) { repo.moveCategory("f$it", "t$it") }
        assertTrue(repo.isAisDisabled)
        assertEquals(3, moveCalls)

        // Cooldown expires -> next call is a half-open probe
        nowMs += 30_000L
        assertFalse(repo.isAisDisabled)

        // Local non-HTTP Throwable during probe must propagate and release probeInFlight WITHOUT closing OPEN breaker
        mode = "local"
        try {
            repo.moveCategory("f-probe-local", "t-probe")
            fail("Expected local IllegalStateException to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("Local client error", e.message)
        }
        assertEquals(4, moveCalls)

        // Because breaker remained OPEN (not reset to CLOSED), a single 503 on the next probe immediately re-opens it
        mode = "503"
        repo.moveCategory("f-probe-503", "t-probe")
        assertEquals(5, moveCalls)
        assertTrue("Single 503 on subsequent probe must immediately re-open breaker", repo.isAisDisabled)

        // After another cooldown, a successful probe closes the breaker
        nowMs += 30_000L
        mode = "ok"
        assertEquals("ais-moved-f-recover", repo.moveCategory("f-recover", "t-recover"))
        assertEquals(6, moveCalls)
        assertFalse(repo.isAisDisabled)
    }

    @Test
    fun copyItemNeverFabricatesOrEchoesIdsOverUdpOrAis() = runBlocking {
        val folderUuid = "00000000-0000-4000-8000-000000000010"
        val itemUuid = "10000000-0000-4000-8000-000000000020"
        val serverCopyUuid = "20000000-0000-4000-8000-000000000030"

        // 1. UDP without packetSender returns null instead of fabricating a client UUID.
        val noSenderRepo = InventoryRepository(null, UdpInventoryDataSource(packetSender = null))
        assertNull(noSenderRepo.copyItem(itemUuid, folderUuid, "Copied"))

        // 2. UDP packetSender returning null, blank, itemUuid, or folderUuid is rejected as null; distinct copy UUID succeeds.
        val senderResults = ArrayDeque(listOf(null, "", "   ", itemUuid, folderUuid, serverCopyUuid))
        val sender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun updateFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun moveFolder(folderId: java.util.UUID, targetFolderId: java.util.UUID) = Unit
            override fun removeFolder(folderId: java.util.UUID) = Unit
            override fun purgeFolder(folderId: java.util.UUID) = Unit
            override fun moveItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String) = Unit
            override suspend fun copyItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String): String? = senderResults.removeFirst()
            override fun removeItem(itemId: java.util.UUID) = Unit
        }
        val udpRepo = InventoryRepository(null, UdpInventoryDataSource(packetSender = sender))
        repeat(5) {
            assertNull(udpRepo.copyItem(itemUuid, folderUuid, "Copied"))
        }
        assertEquals(serverCopyUuid, udpRepo.copyItem(itemUuid, folderUuid, "Copied"))

        // 3. Even when AIS is configured, copyItem routes directly to UDP without hitting AIS transport
        // and still enforces server-confirmed non-echoed copy UUIDs.
        var aisCalls = 0
        val aisClient = AisClient(
            OkHttpAisTransport { _, _, _, _ ->
                aisCalls++
                throw AssertionError("copyItem must not invoke AIS transport")
            },
            "http://grid.example/ais",
        )
        val aisNoSenderRepo = InventoryRepository(aisClient, UdpInventoryDataSource(packetSender = null))
        assertNull(aisNoSenderRepo.copyItem(itemUuid, folderUuid))
        assertEquals(0, aisCalls)

        val aisSenderResults = ArrayDeque(listOf(null, "", itemUuid, folderUuid, serverCopyUuid))
        val aisUdpSender = object : UdpInventoryPacketSender {
            override fun createFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun updateFolder(folderId: java.util.UUID, parentId: java.util.UUID, name: String, folderType: Int) = Unit
            override fun moveFolder(folderId: java.util.UUID, targetFolderId: java.util.UUID) = Unit
            override fun removeFolder(folderId: java.util.UUID) = Unit
            override fun purgeFolder(folderId: java.util.UUID) = Unit
            override fun moveItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String) = Unit
            override suspend fun copyItem(itemId: java.util.UUID, targetFolderId: java.util.UUID, newName: String): String? = aisSenderResults.removeFirst()
            override fun removeItem(itemId: java.util.UUID) = Unit
        }
        val aisRepo = InventoryRepository(aisClient, UdpInventoryDataSource(packetSender = aisUdpSender))
        repeat(4) {
            assertNull(aisRepo.copyItem(itemUuid, folderUuid))
        }
        assertEquals(serverCopyUuid, aisRepo.copyItem(itemUuid, folderUuid))
        assertEquals(0, aisCalls)
    }
}
