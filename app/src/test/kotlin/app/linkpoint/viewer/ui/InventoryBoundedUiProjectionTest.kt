package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import java.util.UUID
import java.util.concurrent.Executors

class InventoryBoundedUiProjectionTest {

    private fun readUiSource(fileName: String): String = listOf(
        File("src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
        File("app/src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
    ).firstOrNull { it.exists() }?.readText()
        ?: error("Could not locate $fileName")

    private fun testItem(
        id: UUID,
        parentId: UUID,
        name: String,
        assetType: Int,
        assetId: UUID? = UUID(20, id.leastSignificantBits),
    ): InventoryItem = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = assetType,
        description = "",
        assetId = assetId,
    )

    @Test
    fun pruneSelectionChecksOnlySelectedIdsAndPrunesMissingEntries() {
        val rootId = UUID(0, 1)
        val folderId = UUID(0, 2)
        val itemId = UUID(1, 1)
        val missingId = UUID(1, 99)

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, UUID(0, 0), "Root", typeDefault = 8, version = 1),
                folderId to InventoryFolder(folderId, rootId, "Subfolder", typeDefault = -1, version = 1),
            ),
            items = mapOf(
                folderId to listOf(
                    InventoryItem(
                        id = itemId,
                        parentId = folderId,
                        name = "Shirt",
                        assetType = 5,
                        invType = 18,
                        description = "",
                        assetId = UUID(2, 1),
                    ),
                ),
            ),
            loaded = setOf(rootId, folderId),
        )

        val empty = InventorySelectionState()
        assertSame(empty, InventoryActionLogic.pruneSelection(empty, state))

        val allValid = InventorySelectionState(isMultiSelectMode = true, selectedIds = setOf(folderId, itemId))
        assertSame(allValid, InventoryActionLogic.pruneSelection(allValid, state))

        val mixed = InventorySelectionState(isMultiSelectMode = true, selectedIds = setOf(folderId, itemId, missingId))
        val pruned = InventoryActionLogic.pruneSelection(mixed, state)
        assertEquals(setOf(folderId, itemId), pruned.selectedIds)
        assertTrue(pruned.isMultiSelectMode)
    }

    @Test
    fun projectInventoryTexturesOffMainThreadFiltersDeduplicatesSortsAndRunsOffCallerThread() = runBlocking {
        val folderA = UUID(0, 10)
        val folderB = UUID(0, 11)
        val dupAssetId = UUID(10, 1)
        val alphaAssetId = UUID(10, 2)
        val zetaAssetId = UUID(10, 3)

        val items = mapOf(
            folderA to listOf(
                InventoryItem(UUID(1, 1), folderA, "zeta Texture", assetType = 0, invType = 0, description = "", assetId = zetaAssetId),
                InventoryItem(UUID(1, 2), folderA, "Dup Texture", assetType = 0, invType = 0, description = "", assetId = dupAssetId),
                InventoryItem(UUID(1, 3), folderA, "Not A Texture", assetType = 6, invType = 6, description = "", assetId = UUID(10, 4)),
                InventoryItem(UUID(1, 4), folderA, "Null Asset Texture", assetType = 0, invType = 0, description = "", assetId = null),
            ),
            folderB to listOf(
                InventoryItem(UUID(1, 5), folderB, "Alpha Texture", assetType = 0, invType = 0, description = "", assetId = alphaAssetId),
                InventoryItem(UUID(1, 6), folderB, "Dup Texture Copy", assetType = 0, invType = 0, description = "", assetId = dupAssetId),
            ),
        )

        val callerThread = Thread.currentThread().name
        var workerThread = ""
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "texture-projection-worker").apply { isDaemon = true }
        }
        val bgDispatcher = executor.asCoroutineDispatcher()
        try {
            val projection = kotlinx.coroutines.withContext(bgDispatcher) {
                workerThread = Thread.currentThread().name
                projectInventoryTexturesOffMainThread(items, bgDispatcher)
            }
            assertTrue(workerThread.startsWith("texture-projection-worker"))
            assertFalse(workerThread == callerThread)
            assertEquals(listOf("Alpha Texture", "Dup Texture", "zeta Texture"), projection.textures.map { it.name })
            assertEquals("Alpha Texture", projection.nameByAssetId[alphaAssetId])
            assertEquals("Dup Texture", projection.nameByAssetId[dupAssetId])
            assertEquals("zeta Texture", projection.nameByAssetId[zetaAssetId])
            assertEquals(3, projection.nameByAssetId.size)
        } finally {
            bgDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun projectItemsByAssetTypeOffMainThreadMatchesLegacyFilterDedupSortAndRunsOffCallerThread() = runBlocking {
        val folderA = UUID(0, 20)
        val folderB = UUID(0, 21)
        val dupAnimId = UUID(2, 1)
        val dupNoteId = UUID(2, 2)
        val dupGestureId = UUID(2, 3)

        val items = mapOf(
            folderA to listOf(
                testItem(UUID(2, 10), folderA, "zeta Walk", InventoryActionLogic.ASSET_ANIMATION),
                testItem(dupAnimId, folderA, "Dance First", InventoryActionLogic.ASSET_ANIMATION),
                testItem(UUID(2, 11), folderA, "zhao Config", InventoryActionLogic.ASSET_NOTECARD),
                testItem(dupNoteId, folderA, "Alpha Note", InventoryActionLogic.ASSET_NOTECARD),
                testItem(UUID(2, 12), folderA, "wave Hello", InventoryActionLogic.ASSET_GESTURE),
                testItem(dupGestureId, folderA, "Cheer First", InventoryActionLogic.ASSET_GESTURE),
                testItem(UUID(2, 13), folderA, "Ignored Object", InventoryActionLogic.ASSET_OBJECT),
            ),
            folderB to listOf(
                testItem(UUID(2, 14), folderB, "alpha Stand", InventoryActionLogic.ASSET_ANIMATION),
                testItem(dupAnimId, folderB, "Dance Duplicate", InventoryActionLogic.ASSET_ANIMATION),
                testItem(UUID(2, 15), folderB, "Beta Note", InventoryActionLogic.ASSET_NOTECARD),
                testItem(dupNoteId, folderB, "Alpha Note Duplicate", InventoryActionLogic.ASSET_NOTECARD),
                testItem(UUID(2, 16), folderB, "Applause", InventoryActionLogic.ASSET_GESTURE),
                testItem(dupGestureId, folderB, "Cheer Duplicate", InventoryActionLogic.ASSET_GESTURE),
            ),
        )

        val callerThread = Thread.currentThread().name
        var workerThread = ""
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "asset-projection-worker").apply { isDaemon = true }
        }
        val bgDispatcher = executor.asCoroutineDispatcher()
        try {
            val assetTypes = listOf(
                InventoryActionLogic.ASSET_ANIMATION,
                InventoryActionLogic.ASSET_NOTECARD,
                InventoryActionLogic.ASSET_GESTURE,
            )
            for (assetType in assetTypes) {
                val expected = items.values
                    .flatten()
                    .filter { it.assetType == assetType }
                    .distinctBy { it.id }
                    .sortedBy { it.name.lowercase() }

                val actual = kotlinx.coroutines.withContext(bgDispatcher) {
                    workerThread = Thread.currentThread().name
                    InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
                        items = items,
                        assetType = assetType,
                        dispatcher = bgDispatcher,
                    )
                }

                assertTrue(workerThread.startsWith("asset-projection-worker"))
                assertFalse(workerThread == callerThread)
                assertEquals(expected, actual)
            }
            assertTrue(InventoryActionLogic.projectItemsByAssetType(emptyMap(), InventoryActionLogic.ASSET_ANIMATION).isEmpty())
        } finally {
            bgDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun selectTopAttachableItemsOffMainThreadMatchesLegacySortAndRunsOffCallerThread() = runBlocking {
        val folderA = UUID(0, 30)
        val folderB = UUID(0, 31)
        val items = mapOf(
            folderA to listOf(
                testItem(UUID(3, 1), folderA, "zeta Hat", InventoryActionLogic.ASSET_OBJECT),
                testItem(UUID(3, 2), folderA, "Beta Cape", InventoryActionLogic.ASSET_CLOTHING),
                testItem(UUID(3, 3), folderA, "delta Ring", InventoryActionLogic.ASSET_OBJECT),
            ),
            folderB to listOf(
                testItem(UUID(3, 4), folderB, "alpha Boots", InventoryActionLogic.ASSET_CLOTHING),
                testItem(UUID(3, 5), folderB, "Gamma Sword", InventoryActionLogic.ASSET_OBJECT),
            ),
        )

        val callerThread = Thread.currentThread().name
        var workerThread = ""
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "attachable-projection-worker").apply { isDaemon = true }
        }
        val bgDispatcher = executor.asCoroutineDispatcher()
        try {
            val expectedTop3 = items.values.flatten().sortedBy { it.name.lowercase() }.take(3)
            val actualTop3 = kotlinx.coroutines.withContext(bgDispatcher) {
                workerThread = Thread.currentThread().name
                InventoryActionLogic.selectTopAttachableItemsOffMainThread(
                    items = items,
                    limit = 3,
                    dispatcher = bgDispatcher,
                )
            }
            assertTrue(workerThread.startsWith("attachable-projection-worker"))
            assertFalse(workerThread == callerThread)
            assertEquals(expectedTop3, actualTop3)

            val expectedAll = items.values.flatten().sortedBy { it.name.lowercase() }
            assertEquals(expectedAll, InventoryActionLogic.selectTopAttachableItems(items, limit = 100))
            assertTrue(InventoryActionLogic.selectTopAttachableItems(items, limit = 0).isEmpty())
            assertTrue(InventoryActionLogic.selectTopAttachableItems(emptyMap(), limit = 100).isEmpty())
        } finally {
            bgDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun selectTopAttachableItemsAt50kItemsMatchesFullSort() {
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
                    testItem(
                        id = UUID(200L, seq),
                        parentId = folderId,
                        name = name,
                        assetType = InventoryActionLogic.ASSET_OBJECT,
                    ),
                )
                seq++
            }
            items[folderId] = folderList
        }
        assertEquals(totalItems, seq.toInt())

        val expectedTop100 = items.values
            .flatten()
            .sortedWith(InventoryActionLogic.itemNameComparator())
            .take(100)

        val actualTop100 = InventoryActionLogic.selectTopAttachableItems(items, limit = 100)
        assertEquals(100, actualTop100.size)
        assertEquals(expectedTop100, actualTop100)
    }

    @Test
    fun uiScreensAvoidMainThreadFullInventoryScansAndPinActiveNavigationPath() {
        data class SourceGuardrail(
            val fileName: String,
            val required: List<Pair<String, String>>,
            val forbidden: List<Pair<String, String>> = emptyList(),
        )

        val guardrails = listOf(
            SourceGuardrail(
                fileName = "InfoScreens.kt",
                required = listOf(
                    "InfoScreens must prune selection via InventoryActionLogic.pruneSelection" to
                        "InventoryActionLogic.pruneSelection(selectionState, inv)",
                    "InfoScreens must pin active navigation path on ViewerSession" to
                        "host.session.setActiveInventoryPath(",
                    "PostGroupNoticeDialog must open GroupNoticeAttachmentPickerSheet" to
                        "GroupNoticeAttachmentPickerSheet(",
                    "PostGroupNoticeDialog must short-circuit attachment availability check" to
                        "inv.items.values.any { it.isNotEmpty() }",
                ),
                forbidden = listOf(
                    "InfoScreens must not allocate full-inventory validIds set in multi-select pruning" to
                        "val validIds = buildSet",
                    "PostGroupNoticeDialog must not flatten and sort all inventory items on the main thread" to
                        "inv.items.values.flatten().sortedBy { it.name.lowercase() }.take(100)",
                ),
            ),
            SourceGuardrail(
                fileName = "InventorySharePickerSheet.kt",
                required = listOf(
                    "InventorySharePickerSheet must run global search off the main thread" to
                        "InventorySharePickerLogic.filterEntriesOffMainThread(",
                    "InventorySharePickerSheet must coalesce search queries during inventory crawls" to
                        "InventoryActionLogic.queryCoalescingDelayMs(",
                    "InventorySharePickerSheet must dispatch global search on Dispatchers.Default" to
                        "Dispatchers.Default",
                ),
            ),
            SourceGuardrail(
                fileName = "OutfitsAppearanceScreen.kt",
                required = listOf(
                    "OutfitsAppearanceScreen must project textures off the main thread on Dispatchers.Default" to
                        "projectInventoryTexturesOffMainThread(inv.items, Dispatchers.Default)",
                ),
            ),
            SourceGuardrail(
                fileName = "WorldAoDrawer.kt",
                required = listOf(
                    "WorldAoDrawer must project animations and notecards off the main thread" to
                        "InventoryActionLogic.projectItemsByAssetTypeOffMainThread(",
                    "WorldAoDrawer must gate animation projection on !collapsed && showAnimPicker" to
                        "if (collapsed || !showAnimPicker)",
                    "WorldAoDrawer must gate notecard projection on !collapsed && showNotecardPicker" to
                        "if (collapsed || !showNotecardPicker)",
                ),
                forbidden = listOf(
                    "WorldAoDrawer must not flatten inv.items during composition" to
                        ".flatten()",
                    "WorldAoDrawer must not sort inventory items with lowercase() on the main thread" to
                        ".sortedBy { it.name.lowercase() }",
                ),
            ),
            SourceGuardrail(
                fileName = "GesturesScreen.kt",
                required = listOf(
                    "GesturesScreen must project gestures off the main thread" to
                        "InventoryActionLogic.projectItemsByAssetTypeOffMainThread(",
                    "GesturesScreen must filter gestures with ASSET_GESTURE" to
                        "InventoryActionLogic.ASSET_GESTURE",
                ),
                forbidden = listOf(
                    "GesturesScreen must not flatten inv.items during composition" to
                        "inv.items.values.flatten()",
                    "GesturesScreen must not sort gestures with lowercase() on the main thread" to
                        ".sortedBy { it.name.lowercase() }",
                ),
            ),
        )

        for (guardrail in guardrails) {
            val src = readUiSource(guardrail.fileName)
            for ((message, snippet) in guardrail.required) {
                assertTrue(message, src.contains(snippet))
            }
            for ((message, snippet) in guardrail.forbidden) {
                assertFalse(message, src.contains(snippet))
            }
        }
    }
}
