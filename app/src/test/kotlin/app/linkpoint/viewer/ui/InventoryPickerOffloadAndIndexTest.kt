package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Behavioral tests for bounded top-80 task-inventory candidate selection and off-main-thread
 * inventory picker filtering/sorting helpers.
 */
class InventoryPickerOffloadAndIndexTest {

    @Test
    fun filterAddToTaskInventoryCandidatesBoundedHeapMatchesFullSortExcludesLinksTrashLibraryAndFiltersByNameOrType() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000601")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000602")
        val scriptsId = UUID.fromString("00000000-0000-4000-8000-000000000603")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000604")
        val trashSubId = UUID.fromString("00000000-0000-4000-8000-000000000605")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000606")
        val libOwnerId = UUID.fromString("ba2a564a-f0f1-4b82-9c61-b7520bfcd09f")
        val detachedLibParentId = UUID.fromString("00000000-0000-4000-8000-000000000607")

        val rng = Random(1234L)
        val prefixes = arrayOf("Alpha", "beta", "Gamma", "delta", "Epsilon", "zeta", "Omega")
        val personalObjects = ArrayList<InventoryItem>(180)
        for (i in 0 until 180) {
            val prefix = prefixes[rng.nextInt(prefixes.size)]
            val code = rng.nextInt(100_000).toString().padStart(5, '0')
            val _ = personalObjects.add(
                InventoryItem(
                    id = UUID(600L, i.toLong()),
                    parentId = objectsId,
                    name = "$prefix-Widget-$code-$i",
                    assetType = InventoryActionLogic.ASSET_OBJECT,
                    invType = InventoryActionLogic.ASSET_OBJECT,
                    description = "",
                    assetId = UUID(60L, i.toLong()),
                ),
            )
        }
        val scriptItem = InventoryItem(
            id = UUID(600L, 500L),
            parentId = scriptsId,
            name = "ZzDoorController",
            assetType = InventoryActionLogic.ASSET_SCRIPT,
            invType = InventoryActionLogic.ASSET_SCRIPT,
            description = "",
            assetId = UUID(60L, 500L),
        )
        val linkItem = InventoryItem(
            id = UUID(600L, 501L),
            parentId = objectsId,
            name = "AAA Link Item",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = InventoryActionLogic.ASSET_OBJECT,
            description = "",
            assetId = personalObjects.first().id,
        )
        val trashItem = InventoryItem(
            id = UUID(600L, 502L),
            parentId = trashId,
            name = "AAA Trashed Item",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = InventoryActionLogic.ASSET_OBJECT,
            description = "",
            assetId = UUID(60L, 502L),
        )
        val nestedTrashItem = InventoryItem(
            id = UUID(600L, 503L),
            parentId = trashSubId,
            name = "AAA Nested Trash",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = InventoryActionLogic.ASSET_OBJECT,
            description = "",
            assetId = UUID(60L, 503L),
        )
        val libItem = InventoryItem(
            id = UUID(600L, 504L),
            parentId = libRootId,
            name = "AAA Library Item",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = InventoryActionLogic.ASSET_OBJECT,
            description = "",
            assetId = UUID(60L, 504L),
            ownerId = libOwnerId,
        )
        val detachedLibItem = InventoryItem(
            id = UUID(600L, 505L),
            parentId = detachedLibParentId,
            name = "AAA Detached Library Item",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = InventoryActionLogic.ASSET_OBJECT,
            description = "",
            assetId = UUID(60L, 505L),
            ownerId = libOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                scriptsId to InventoryFolder(scriptsId, rootId, "Scripts", 10, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                trashSubId to InventoryFolder(trashSubId, trashId, "Old", -1, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
            ),
            items = mapOf(
                objectsId to (personalObjects + linkItem),
                scriptsId to listOf(scriptItem),
                trashId to listOf(trashItem),
                trashSubId to listOf(nestedTrashItem),
                libRootId to listOf(libItem),
                detachedLibParentId to listOf(detachedLibItem),
            ),
            loaded = setOf(rootId, objectsId, scriptsId, trashId, trashSubId, libRootId),
        )

        val expectedAllTop80 = (personalObjects + scriptItem)
            .sortedWith(InventoryActionLogic.itemNameComparator())
            .take(80)
        val actualAllTop80 = filterAddToTaskInventoryCandidates(state, "")
        assertEquals(80, actualAllTop80.size)
        assertEquals(expectedAllTop80, actualAllTop80)

        // Filter by item name
        val byName = filterAddToTaskInventoryCandidates(state, "doorcontroller")
        assertEquals(listOf(scriptItem), byName)

        // Filter by assetTypeLabel ("Script")
        val byTypeLabel = filterAddToTaskInventoryCandidates(state, "script")
        assertEquals(listOf(scriptItem), byTypeLabel)

        // Off-main-thread dispatch matches sync output and runs on worker thread
        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                workerThread.set(Thread.currentThread().name)
                runnable.run()
            }.apply { name = "task-candidates-offload-worker" }
        }
        try {
            val asyncTop80 = filterAddToTaskInventoryCandidatesOffMainThread(
                inventoryState = state,
                query = "",
                dispatcher = executor.asCoroutineDispatcher(),
            )
            assertEquals(actualAllTop80, asyncTop80)
            assertNotEquals(callerThread, workerThread.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun collectWardrobeCandidatesOffMainThreadMatchesSyncAndRunsOnWorkerThread() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000701")
        val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000702")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000703")
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000704")

        val alphaShirt = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000711"),
            parentId = clothingId,
            name = "Alpha Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000721"),
            flags = WearableType.SHIRT.code,
        )
        val umlautShirt = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000712"),
            parentId = clothingId,
            name = "Äpfel Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000722"),
            flags = WearableType.SHIRT.code,
        )
        val zebraShirt = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000713"),
            parentId = clothingId,
            name = "Zebra Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000723"),
            flags = WearableType.SHIRT.code,
        )
        val trashedShirt = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000714"),
            parentId = trashId,
            name = "AAA Trashed Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000724"),
            flags = WearableType.SHIRT.code,
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            ),
            items = mapOf(
                clothingId to listOf(zebraShirt, umlautShirt, alphaShirt),
                trashId to listOf(trashedShirt),
            ),
            loaded = setOf(rootId, clothingId, trashId, cofId),
        )

        val expectedAll = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = state,
            wornWearableIds = setOf(zebraShirt.id),
            attachedIds = emptySet(),
            filterSlot = WearableType.SHIRT,
            query = "shirt",
            locale = Locale.GERMANY,
        )
        assertEquals(listOf("Alpha Shirt", "Äpfel Shirt", "Zebra Shirt"), expectedAll.map { it.resolvedName })

        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                workerThread.set(Thread.currentThread().name)
                runnable.run()
            }.apply { name = "wardrobe-picker-offload-worker" }
        }
        try {
            val asyncResult = BomLayerManagerLogic.collectWardrobeCandidatesOffMainThread(
                inv = state,
                wornWearableIds = setOf(zebraShirt.id),
                attachedIds = emptySet(),
                filterSlot = WearableType.SHIRT,
                query = "shirt",
                dispatcher = executor.asCoroutineDispatcher(),
                locale = Locale.GERMANY,
            )
            assertEquals(expectedAll, asyncResult)
            assertNotEquals(callerThread, workerThread.get())
            assertEquals("wardrobe-picker-offload-worker", workerThread.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun collectProfilePickerTexturesOffMainThreadMatchesSyncAndRunsOnWorkerThread() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000801")
        val texturesId = UUID.fromString("00000000-0000-4000-8000-000000000802")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000803")

        val zebraTex = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000811"),
            parentId = texturesId,
            name = "Zèbre Portrait",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "portrait",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000821"),
        )
        val eclairTex = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000812"),
            parentId = texturesId,
            name = "Éclair Portrait",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "portrait",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000822"),
        )
        val cafeTex = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000813"),
            parentId = texturesId,
            name = "Café Portrait",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "portrait",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000823"),
        )
        val trashedTex = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000814"),
            parentId = trashId,
            name = "AAA Trashed Portrait",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "portrait",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000824"),
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                texturesId to InventoryFolder(texturesId, rootId, "Textures", 0, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            ),
            items = mapOf(
                texturesId to listOf(zebraTex, eclairTex, cafeTex),
                trashId to listOf(trashedTex),
            ),
            loaded = setOf(rootId, texturesId, trashId),
        )

        val expected = collectProfilePickerTextures(
            inventory = state,
            query = "portrait",
            useLibrary = false,
            locale = Locale.FRANCE,
        )
        assertEquals(listOf("Café Portrait", "Éclair Portrait", "Zèbre Portrait"), expected.map { it.displayName })

        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                workerThread.set(Thread.currentThread().name)
                runnable.run()
            }.apply { name = "profile-texture-picker-offload-worker" }
        }
        try {
            val asyncResult = collectProfilePickerTexturesOffMainThread(
                inventory = state,
                query = "portrait",
                useLibrary = false,
                dispatcher = executor.asCoroutineDispatcher(),
                locale = Locale.FRANCE,
            )
            assertEquals(expected, asyncResult)
            assertNotEquals(callerThread, workerThread.get())
            assertEquals("profile-texture-picker-offload-worker", workerThread.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun collectSettingsItemsOffMainThreadMatchesSyncAndRunsOnWorkerThread() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000901")
        val settingsId = UUID.fromString("00000000-0000-4000-8000-000000000902")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000903")

        val zebraSky = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000911"),
            parentId = settingsId,
            name = "Zapato Sunset",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "sky",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000921"),
            flags = 0,
        )
        val arbolSky = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000912"),
            parentId = settingsId,
            name = "Árbol Sunset",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "sky",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000922"),
            flags = 0,
        )
        val casaSky = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000913"),
            parentId = settingsId,
            name = "Casa Sunset",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "sky",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000923"),
            flags = 0,
        )
        val trashedSky = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000914"),
            parentId = trashId,
            name = "AAA Trashed Sunset",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "sky",
            assetId = UUID.fromString("00000000-0000-4000-8000-000000000924"),
            flags = 0,
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                settingsId to InventoryFolder(settingsId, rootId, "Settings", 56, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            ),
            items = mapOf(
                settingsId to listOf(zebraSky, arbolSky, casaSky),
                trashId to listOf(trashedSky),
            ),
            loaded = setOf(rootId, settingsId, trashId),
        )

        val spanish = Locale.forLanguageTag("es")
        val expected = InventoryActionLogic.collectSettingsItems(
            state = state,
            query = "sunset",
            locale = spanish,
        )
        assertEquals(listOf("Árbol Sunset", "Casa Sunset", "Zapato Sunset"), expected.map { it.name })

        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                workerThread.set(Thread.currentThread().name)
                runnable.run()
            }.apply { name = "environments-picker-offload-worker" }
        }
        try {
            val asyncResult = InventoryActionLogic.collectSettingsItemsOffMainThread(
                state = state,
                query = "sunset",
                dispatcher = executor.asCoroutineDispatcher(),
                locale = spanish,
            )
            assertEquals(expected, asyncResult)
            assertNotEquals(callerThread, workerThread.get())
            assertEquals("environments-picker-offload-worker", workerThread.get())
        } finally {
            executor.shutdownNow()
        }
    }
}
