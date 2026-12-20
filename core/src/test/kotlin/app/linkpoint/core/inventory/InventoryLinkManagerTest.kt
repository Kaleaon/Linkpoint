package app.linkpoint.core.inventory

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class InventoryLinkManagerTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val outfitSummerId = UUID.fromString("00000000-0000-4000-8000-000000000049")
    private val outfitClubId = UUID.fromString("00000000-0000-4000-8000-000000000050")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val libOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private val sourceBody = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000010"),
        parentId = clothingId,
        name = "Maitreya LaraX Body v5.3",
        assetType = InventoryLinkScanner.ASSET_CLOTHING,
        invType = InventoryLinkScanner.INV_TYPE_WEARABLE,
        description = "Old body",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000010"),
        flags = 4, // Shirt (stackable)
    )

    private val replacementBody = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000011"),
        parentId = clothingId,
        name = "Maitreya LaraX Body v5.4",
        assetType = InventoryLinkScanner.ASSET_CLOTHING,
        invType = InventoryLinkScanner.INV_TYPE_WEARABLE,
        description = "Updated body",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000011"),
        flags = 4,
    )

    private fun baseFolders(): Map<UUID, InventoryFolder> = mapOf(
        rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
        clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
        cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
        myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
        outfitSummerId to InventoryFolder(outfitSummerId, myOutfitsId, "Summer Casual Outfit", 47, 1),
        outfitClubId to InventoryFolder(outfitClubId, myOutfitsId, "Club Neon Outfit", 47, 1),
        libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
        libOutfitsId to InventoryFolder(libOutfitsId, libRootId, "Starter Outfits", 47, 1),
    )

    private fun makeLink(
        id: UUID,
        parentId: UUID,
        targetId: UUID?,
        name: String = "Link",
        assetType: Int = InventoryLinkScanner.ASSET_LINK,
        description: String = "",
        ownerId: UUID = UUID(0L, 0L),
    ): InventoryItem = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = InventoryLinkScanner.INV_TYPE_WEARABLE,
        description = description,
        assetId = targetId,
        ownerId = ownerId,
    )

    private open inner class FakeAis : AisOperations {
        val log = mutableListOf<String>()
        val createdRequests = mutableListOf<Pair<String, AisLinkRequest>>()
        val deletedIds = mutableListOf<String>()

        override suspend fun copyCategory(folderId: String, targetFolderId: String): String = "copied"
        override suspend fun moveCategory(folderId: String, targetFolderId: String): String = "moved"
        override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = "folder"
        override suspend fun deleteFolder(folderId: String): Boolean = true
        override suspend fun deleteItem(itemId: String): Boolean {
            log += "delete:$itemId"
            deletedIds += itemId
            return true
        }

        override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
            log += "delete:$itemId"
            deletedIds += itemId
            return AisMutationResult(value = true, categoryVersions = mapOf(outfitSummerId.toString() to 2), usedAis = true)
        }

        override suspend fun postInventory(folderId: String, jsonPayload: String): String = "posted"

        override suspend fun createLinksWithVersions(
            folderId: String,
            links: List<AisLinkRequest>,
        ): AisMutationResult<List<String?>> {
            log += "create:$folderId:${links.size}"
            val ids = links.map { req ->
                createdRequests += folderId to req
                UUID.randomUUID().toString()
            }
            return AisMutationResult(value = ids, categoryVersions = mapOf(folderId to 3), usedAis = true)
        }
    }

    @Test
    fun findAllLinksFindsItemLinksFolderLinksAndBreadcrumbs() {
        val summerLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Maitreya LaraX Body v5.3",
            description = "@401",
        )
        val cofLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = cofId,
            targetId = sourceBody.id,
            name = "Maitreya LaraX Body v5.3",
        )
        val folderLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = outfitClubId,
            targetId = clothingId,
            name = "Clothing Folder Link",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = baseFolders(),
            items = mapOf(
                clothingId to listOf(sourceBody),
                outfitSummerId to listOf(summerLink),
                cofId to listOf(cofLink),
                outfitClubId to listOf(folderLink),
            ),
            loaded = baseFolders().keys,
        )

        val itemMatches = InventoryLinkScanner.findAllLinks(state, sourceBody.id)
        assertEquals(2, itemMatches.size)
        // Mutable outfit link sorts before COF link.
        assertEquals(summerLink.id, itemMatches[0].linkItem.id)
        assertEquals("My Outfits / Summer Casual Outfit", itemMatches[0].folderBreadcrumb)
        assertTrue(itemMatches[0].isInMyOutfits)
        assertTrue(itemMatches[0].preservesWearableLayerOrder)
        assertTrue(itemMatches[0].isMutableInBulk)

        assertEquals(cofLink.id, itemMatches[1].linkItem.id)
        assertTrue(itemMatches[1].isInCurrentOutfit)
        assertFalse(itemMatches[1].isMutableInBulk)

        val folderMatches = InventoryLinkScanner.findAllLinks(state, clothingId)
        assertEquals(1, folderMatches.size)
        assertEquals(folderLink.id, folderMatches[0].linkItem.id)
        assertEquals("My Outfits / Club Neon Outfit", folderMatches[0].folderBreadcrumb)
    }

    @Test
    fun findBrokenLinksRespectsPartialCrawlGuardrailAndScopeFilter() {
        val missingTargetId = UUID.fromString("99999999-0000-4000-8000-000000000099")
        val missingFolderId = UUID.fromString("99999999-0000-4000-8000-000000000098")
        val cycleAId = UUID.fromString("30000000-0000-4000-8000-000000000010")
        val cycleBId = UUID.fromString("30000000-0000-4000-8000-000000000011")

        val unresolvedInOutfit = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = missingTargetId,
            name = "Possibly Unloaded Item",
        )
        val zeroTargetInOutfit = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitSummerId,
            targetId = UUID(0L, 0L),
            name = "Zero UUID Link",
        )
        val selfCycleInClothing = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = clothingId,
            targetId = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            name = "Self Cycle Link",
        )
        val cycleA = makeLink(cycleAId, outfitClubId, cycleBId, "Cycle A")
        val cycleB = makeLink(cycleBId, outfitClubId, cycleAId, "Cycle B")
        val brokenFolderLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000004"),
            parentId = clothingId,
            targetId = missingFolderId,
            name = "Missing Folder Shortcut",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = baseFolders(),
            items = mapOf(
                outfitSummerId to listOf(unresolvedInOutfit, zeroTargetInOutfit),
                outfitClubId to listOf(cycleA, cycleB),
                clothingId to listOf(selfCycleInClothing, brokenFolderLink),
            ),
            loaded = setOf(rootId, outfitSummerId, outfitClubId), // Partial crawl!
        )

        // Partial crawl: unresolved non-zero targets MUST NOT be marked broken.
        val partialAll = InventoryLinkScanner.findBrokenLinks(state, BrokenLinkScope.ALL_INVENTORY, isCrawlComplete = false)
        val partialIds = partialAll.map { it.linkItem.id }.toSet()
        assertFalse(unresolvedInOutfit.id in partialIds)
        assertFalse(brokenFolderLink.id in partialIds)
        assertTrue(zeroTargetInOutfit.id in partialIds)
        assertTrue(selfCycleInClothing.id in partialIds)
        assertTrue(cycleAId in partialIds)
        assertTrue(cycleBId in partialIds)

        // Complete crawl + MY_OUTFITS scope: excludes clothingId entries, includes outfit unresolved.
        val completeOutfits = InventoryLinkScanner.findBrokenLinks(state, BrokenLinkScope.MY_OUTFITS, isCrawlComplete = true)
        val completeOutfitIds = completeOutfits.map { it.linkItem.id }.toSet()
        assertTrue(unresolvedInOutfit.id in completeOutfitIds)
        assertTrue(zeroTargetInOutfit.id in completeOutfitIds)
        assertTrue(cycleAId in completeOutfitIds)
        assertFalse(selfCycleInClothing.id in completeOutfitIds)
        assertFalse(brokenFolderLink.id in completeOutfitIds)

        // Complete crawl + ALL_INVENTORY scope: includes all 6 broken links.
        val completeAll = InventoryLinkScanner.findBrokenLinks(state, BrokenLinkScope.ALL_INVENTORY, isCrawlComplete = true)
        assertEquals(6, completeAll.size)
    }

    @Test
    fun replaceLinksSkipsCofAndLibraryPreservesBomLayerOrderAndCreatesBeforeDeleting() = runTest {
        val summerLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = sourceBody.name,
            description = "@402",
        )
        val cofLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = cofId,
            targetId = sourceBody.id,
            name = sourceBody.name,
            description = "@400",
        )
        val libLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = libOutfitsId,
            targetId = sourceBody.id,
            name = sourceBody.name,
            ownerId = libOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = baseFolders(),
            items = mapOf(
                clothingId to listOf(sourceBody, replacementBody),
                outfitSummerId to listOf(summerLink),
                cofId to listOf(cofLink),
                libOutfitsId to listOf(libLink),
            ),
            loaded = baseFolders().keys,
        )

        val fakeAis = FakeAis()
        val appliedVersions = mutableMapOf<String, Int>()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
            onApplyCategoryVersions = { appliedVersions.putAll(it) },
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(summerLink, cofLink, libLink),
            replacementTarget = replacementBody,
        )

        assertEquals(1, result.succeededCount)
        assertEquals(2, result.skippedCount)
        assertEquals(0, result.failedCount)
        assertFalse(result.cancelled)
        assertEquals(setOf(outfitSummerId), result.affectedFolderIds)

        // Create MUST happen before Delete.
        assertEquals(listOf("create:$outfitSummerId:1", "delete:${summerLink.id}"), fakeAis.log)
        // BoM @402 description MUST be preserved.
        assertEquals(1, fakeAis.createdRequests.size)
        assertEquals(replacementBody.id.toString(), fakeAis.createdRequests[0].second.targetId)
        assertEquals("@402", fakeAis.createdRequests[0].second.description)
        // COF and Library links MUST never be deleted.
        assertEquals(listOf(summerLink.id.toString()), fakeAis.deletedIds)
        assertTrue(appliedVersions.isNotEmpty())
    }

    @Test
    fun partialCreateFailurePreservesOldLinksWhoseReplacementFailed() = runTest {
        val link1 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 1",
        )
        val link2 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 2",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(link1, link2)),
            loaded = baseFolders().keys,
        )

        val fakeAis = object : FakeAis() {
            override suspend fun createLinksWithVersions(
                folderId: String,
                links: List<AisLinkRequest>,
            ): AisMutationResult<List<String?>> {
                log += "create:$folderId:${links.size}"
                // First link succeeded, second failed (null ID).
                return AisMutationResult(
                    value = listOf(UUID.randomUUID().toString(), null),
                    categoryVersions = mapOf(folderId to 4),
                    usedAis = true,
                )
            }
        }
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(link1, link2),
            replacementTarget = replacementBody,
        )

        assertEquals(1, result.succeededCount)
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.failedCount)
        // Only link1 (whose replacement succeeded) may be deleted; link2 MUST be preserved!
        assertEquals(listOf(link1.id.toString()), fakeAis.deletedIds)
    }

    @Test
    fun deleteLinksSupportsUdpFallbackAndSkipsCof() = runTest {
        val summerLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
        )
        val cofLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = cofId,
            targetId = sourceBody.id,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(summerLink), cofId to listOf(cofLink)),
            loaded = baseFolders().keys,
        )

        val udp = UdpInventoryDataSource()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(aisClient = null, udpDataSource = udp),
        )

        val result = coordinator.deleteLinks(state = state, links = listOf(summerLink, cofLink))
        assertEquals(1, result.succeededCount)
        assertEquals(1, result.skippedCount)
        assertEquals(0, result.failedCount)
        assertEquals(setOf(outfitSummerId), result.affectedFolderIds)
        assertEquals(1, udp.operationLog.size)
        assertTrue(udp.operationLog[0].contains(summerLink.id.toString()))
    }

    @Test
    fun cancellationBetweenFolderChunksStopsRemainingFolders() = runTest {
        val summerLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
        )
        val clubLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitClubId,
            targetId = sourceBody.id,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(summerLink), outfitClubId to listOf(clubLink)),
            loaded = baseFolders().keys,
        )

        val firstFolderFinished = CompletableDeferred<Unit>()
        val allowSecondFolder = CompletableDeferred<Unit>()
        val fakeAis = object : FakeAis() {
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
                val res = super.deleteItemWithVersions(itemId)
                if (itemId == summerLink.id.toString()) {
                    val _ = firstFolderFinished.complete(Unit)
                    allowSecondFolder.await()
                }
                return res
            }
        }

        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        var capturedResult: LinkBulkOperationResult? = null
        val job = launch {
            capturedResult = coordinator.deleteLinks(
                state = state,
                links = listOf(summerLink, clubLink),
            )
        }
        firstFolderFinished.await()
        job.cancel()
        val _ = allowSecondFolder.complete(Unit)
        job.join()

        // Club link must never have been deleted because the job was cancelled before folder 2.
        assertEquals(listOf(summerLink.id.toString()), fakeAis.deletedIds)
        capturedResult?.let {
            assertTrue(it.cancelled)
        }
    }

    @Test
    fun replaceLinksHandlesPartialBatchDeleteExceptionAndAppliesVersions() = runTest {
        val link1 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 1",
        )
        val link2 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 2",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(link1, link2)),
            loaded = baseFolders().keys,
        )

        val fakeAis = object : FakeAis() {
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
                if (itemId == link2.id.toString()) {
                    throw IllegalStateException("Delete denied for second link")
                }
                log += "delete:$itemId"
                deletedIds += itemId
                return AisMutationResult(
                    value = true,
                    categoryVersions = mapOf(outfitSummerId.toString() to 9),
                    usedAis = true,
                )
            }
        }
        val appliedVersions = mutableMapOf<String, Int>()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
            onApplyCategoryVersions = { appliedVersions.putAll(it) },
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(link1, link2),
            replacementTarget = replacementBody,
        )

        assertEquals(1, result.succeededCount)
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.failedCount)
        assertFalse(result.cancelled)
        assertEquals(setOf(outfitSummerId), result.affectedFolderIds)
        assertEquals(9, appliedVersions[outfitSummerId.toString()])
        assertEquals(1, result.errors.size)
        assertEquals(LinkBulkFailureKind.PARTIAL_DELETE, result.errors[0].kind)
        assertEquals(outfitSummerId, result.errors[0].folderId)
        assertEquals("Summer Casual Outfit", result.errors[0].folderName)
        assertEquals("Delete denied for second link", result.errors[0].detail)
    }

    @Test
    fun replaceLinksRecordsRemoveOldFailedAndKeepsFolderAffectedAfterCreate() = runTest {
        val link1 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 1",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(link1)),
            loaded = baseFolders().keys,
        )

        val fakeAis = object : FakeAis() {
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> = throw IllegalStateException("Server refused old link delete")
        }
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(link1),
            replacementTarget = replacementBody,
        )

        assertEquals(0, result.succeededCount)
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.failedCount)
        assertFalse(result.cancelled)
        // Replacement link was already created in outfitSummerId, so the folder MUST be marked affected.
        assertEquals(setOf(outfitSummerId), result.affectedFolderIds)
        assertEquals(1, result.errors.size)
        assertEquals(LinkBulkFailureKind.REMOVE_OLD_FAILED, result.errors[0].kind)
        assertEquals(outfitSummerId, result.errors[0].folderId)
        assertEquals("Summer Casual Outfit", result.errors[0].folderName)
        assertEquals("Server refused old link delete", result.errors[0].detail)
    }

    @Test
    fun replaceLinksCreateFailedSkipsTrailingProgressAndDoesNotMarkFolderAffected() = runTest {
        val summerLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Summer Link",
        )
        val clubLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitClubId,
            targetId = sourceBody.id,
            name = "Club Link",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(summerLink), outfitClubId to listOf(clubLink)),
            loaded = baseFolders().keys,
        )

        val fakeAis = object : FakeAis() {
            override suspend fun createLinksWithVersions(
                folderId: String,
                links: List<AisLinkRequest>,
            ): AisMutationResult<List<String?>> {
                if (folderId == outfitSummerId.toString()) {
                    throw IllegalStateException("Create rejected")
                }
                return super.createLinksWithVersions(folderId, links)
            }
        }
        val progressEvents = mutableListOf<LinkBulkProgress>()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(summerLink, clubLink),
            replacementTarget = replacementBody,
            onProgress = { progressEvents += it },
        )

        assertEquals(1, result.succeededCount)
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.failedCount)
        assertFalse(result.cancelled)
        assertEquals(setOf(outfitClubId), result.affectedFolderIds)
        assertEquals(1, result.errors.size)
        assertEquals(LinkBulkFailureKind.CREATE_FAILED, result.errors[0].kind)
        assertEquals(outfitSummerId, result.errors[0].folderId)
        assertEquals("Create rejected", result.errors[0].detail)
        // Folder 1 emits only pre-folder progress (skips trailing progress on CREATE_FAILED),
        // then Folder 2 emits pre-folder progress with completedFolders=1 and trailing progress with completedFolders=2.
        assertEquals(
            listOf(
                LinkBulkProgress(
                    completedFolders = 0,
                    totalFolders = 2,
                    succeededCount = 0,
                    skippedCount = 0,
                    failedCount = 0,
                    currentFolderName = "Summer Casual Outfit",
                ),
                LinkBulkProgress(
                    completedFolders = 1,
                    totalFolders = 2,
                    succeededCount = 0,
                    skippedCount = 0,
                    failedCount = 1,
                    currentFolderName = "Club Neon Outfit",
                ),
                LinkBulkProgress(
                    completedFolders = 2,
                    totalFolders = 2,
                    succeededCount = 1,
                    skippedCount = 0,
                    failedCount = 1,
                    currentFolderName = "Club Neon Outfit",
                ),
            ),
            progressEvents,
        )
    }

    @Test
    fun deleteLinksHandlesPartialBatchDeleteExceptionMarksFolderAffectedAndAppliesVersions() = runTest {
        val link1 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 1",
        )
        val link2 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Link 2",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(link1, link2)),
            loaded = baseFolders().keys,
        )

        val fakeAis = object : FakeAis() {
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> {
                if (itemId == link2.id.toString()) {
                    throw IllegalStateException("Partial delete error")
                }
                log += "delete:$itemId"
                deletedIds += itemId
                return AisMutationResult(
                    value = true,
                    categoryVersions = mapOf(outfitSummerId.toString() to 7),
                    usedAis = true,
                )
            }
        }
        val appliedVersions = mutableMapOf<String, Int>()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
            onApplyCategoryVersions = { appliedVersions.putAll(it) },
        )

        val result = coordinator.deleteLinks(
            state = state,
            links = listOf(link1, link2),
        )

        assertEquals(1, result.succeededCount)
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.failedCount)
        assertFalse(result.cancelled)
        assertEquals(setOf(outfitSummerId), result.affectedFolderIds)
        assertEquals(7, appliedVersions[outfitSummerId.toString()])
        assertEquals(1, result.errors.size)
        assertEquals(LinkBulkFailureKind.PARTIAL_DELETE, result.errors[0].kind)
        assertEquals(outfitSummerId, result.errors[0].folderId)
        assertEquals("Summer Casual Outfit", result.errors[0].folderName)
        assertEquals("Partial delete error", result.errors[0].detail)
    }

    @Test
    fun deleteLinksRecordsDeleteFailedAndOmitsUnaffectedFolders() = runTest {
        val summerLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = "Summer Link",
        )
        val clubLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = outfitClubId,
            targetId = sourceBody.id,
            name = "Club Link",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(outfitSummerId to listOf(summerLink), outfitClubId to listOf(clubLink)),
            loaded = baseFolders().keys,
        )

        val fakeAis = object : FakeAis() {
            override suspend fun deleteItemWithVersions(itemId: String): AisMutationResult<Boolean> = when (itemId) {
                summerLink.id.toString() -> throw IllegalStateException("Hard delete failure")
                else -> AisMutationResult(value = false, categoryVersions = emptyMap(), usedAis = true)
            }
        }
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.deleteLinks(
            state = state,
            links = listOf(summerLink, clubLink),
        )

        assertEquals(0, result.succeededCount)
        assertEquals(0, result.skippedCount)
        assertEquals(2, result.failedCount)
        assertFalse(result.cancelled)
        assertTrue(result.affectedFolderIds.isEmpty())
        assertEquals(1, result.errors.size)
        assertEquals(LinkBulkFailureKind.DELETE_FAILED, result.errors[0].kind)
        assertEquals(outfitSummerId, result.errors[0].folderId)
        assertEquals("Summer Casual Outfit", result.errors[0].folderName)
        assertEquals("Hard delete failure", result.errors[0].detail)
    }

    @Test
    fun buildReplacementLinkRequestRejectsFolderLinkAndLinkTarget() {
        val folderLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000051"),
            parentId = outfitClubId,
            targetId = clothingId,
            name = "Clothing Folder Link",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )
        val itemLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000052"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = sourceBody.name,
            assetType = InventoryLinkScanner.ASSET_LINK,
        )

        var folderLinkRejected = false
        try {
            val _ = InventoryLinkScanner.buildReplacementLinkRequest(folderLink, replacementBody)
        } catch (_: IllegalArgumentException) {
            folderLinkRejected = true
        }
        assertTrue(folderLinkRejected)

        var linkTargetRejected = false
        try {
            val _ = InventoryLinkScanner.buildReplacementLinkRequest(itemLink, itemLink)
        } catch (_: IllegalArgumentException) {
            linkTargetRejected = true
        }
        assertTrue(linkTargetRejected)
    }

    @Test
    fun replaceLinksSkipsAllFolderLinksWithoutCreateOrDeleteCalls() = runTest {
        val folderLink1 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000061"),
            parentId = outfitSummerId,
            targetId = clothingId,
            name = "Clothing Folder Link 1",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )
        val folderLink2 = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000062"),
            parentId = outfitClubId,
            targetId = clothingId,
            name = "Clothing Folder Link 2",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(
                clothingId to listOf(sourceBody, replacementBody),
                outfitSummerId to listOf(folderLink1),
                outfitClubId to listOf(folderLink2),
            ),
            loaded = baseFolders().keys,
        )

        val fakeAis = FakeAis()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(folderLink1, folderLink2),
            replacementTarget = replacementBody,
        )

        assertEquals(0, result.succeededCount)
        assertEquals(2, result.skippedCount)
        assertEquals(0, result.failedCount)
        assertFalse(result.cancelled)
        assertTrue(result.affectedFolderIds.isEmpty())
        assertTrue(fakeAis.log.isEmpty())
        assertTrue(fakeAis.createdRequests.isEmpty())
        assertTrue(fakeAis.deletedIds.isEmpty())
    }

    @Test
    fun replaceLinksWithMixedItemAndFolderLinksSkipsFolderLinksAndReplacesOnlyItemLinks() = runTest {
        val summerItemLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000071"),
            parentId = outfitSummerId,
            targetId = sourceBody.id,
            name = sourceBody.name,
            assetType = InventoryLinkScanner.ASSET_LINK,
            description = "@403",
        )
        val clubFolderLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000072"),
            parentId = outfitClubId,
            targetId = clothingId,
            name = "Clothing Folder Link",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )
        val cofItemLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000073"),
            parentId = cofId,
            targetId = sourceBody.id,
            name = sourceBody.name,
            assetType = InventoryLinkScanner.ASSET_LINK,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(
                clothingId to listOf(sourceBody, replacementBody),
                outfitSummerId to listOf(summerItemLink),
                outfitClubId to listOf(clubFolderLink),
                cofId to listOf(cofItemLink),
            ),
            loaded = baseFolders().keys,
        )

        val fakeAis = FakeAis()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.replaceLinks(
            state = state,
            links = listOf(summerItemLink, clubFolderLink, cofItemLink),
            replacementTarget = replacementBody,
        )

        assertEquals(1, result.succeededCount)
        assertEquals(2, result.skippedCount)
        assertEquals(0, result.failedCount)
        assertEquals(setOf(outfitSummerId), result.affectedFolderIds)
        assertEquals(1, fakeAis.createdRequests.size)
        assertEquals(outfitSummerId.toString(), fakeAis.createdRequests[0].first)
        assertEquals(InventoryLinkScanner.ASSET_LINK, fakeAis.createdRequests[0].second.assetType)
        assertEquals(listOf(summerItemLink.id.toString()), fakeAis.deletedIds)
    }

    @Test
    fun deleteLinksStillDeletesMutableFolderLinksAndSkipsCofFolderLinks() = runTest {
        val mutableFolderLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000081"),
            parentId = outfitClubId,
            targetId = clothingId,
            name = "Clothing Folder Link",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )
        val cofFolderLink = makeLink(
            id = UUID.fromString("30000000-0000-4000-8000-000000000082"),
            parentId = cofId,
            targetId = clothingId,
            name = "COF Clothing Folder Link",
            assetType = InventoryLinkScanner.ASSET_LINK_FOLDER,
        )
        val state = InventoryState(
            rootId = rootId,
            folders = baseFolders(),
            items = mapOf(
                outfitClubId to listOf(mutableFolderLink),
                cofId to listOf(cofFolderLink),
            ),
            loaded = baseFolders().keys,
        )

        val fakeAis = FakeAis()
        val coordinator = InventoryLinkManagerCoordinator(
            repository = InventoryRepository(fakeAis, UdpInventoryDataSource()),
        )

        val result = coordinator.deleteLinks(
            state = state,
            links = listOf(mutableFolderLink, cofFolderLink),
        )

        assertEquals(1, result.succeededCount)
        assertEquals(1, result.skippedCount)
        assertEquals(0, result.failedCount)
        assertEquals(setOf(outfitClubId), result.affectedFolderIds)
        assertEquals(listOf(mutableFolderLink.id.toString()), fakeAis.deletedIds)
    }
}
