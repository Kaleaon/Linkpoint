package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * Behavioral Robolectric Compose tests verifying that [WardrobeLayerPickerSheet],
 * [InventoryTexturePickerDialog], and [MyEnvironmentsPickerSheet] dispatch inventory filtering
 * and Collator sorting off the main thread on initial load, search keystrokes, and inventory updates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class AsyncInventoryPickersRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingWorkerDispatcher(
        threadName: String,
    ) : CoroutineDispatcher() {
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, threadName)
        }
        private val delegate = executor.asCoroutineDispatcher()
        val dispatchedThreadNames = ConcurrentLinkedQueue<String>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            delegate.dispatch(context) {
                val _ = dispatchedThreadNames.add(Thread.currentThread().name)
                block.run()
            }
        }

        fun shutdown() {
            val _ = executor.shutdownNow()
        }
    }

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    @Suppress("UNCHECKED_CAST")
    private fun setInventory(host: ViewerHost, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory").apply {
            isAccessible = true
        }
        val flow = field.get(host.session) as MutableStateFlow<InventoryState>
        flow.value = state
    }

    private fun awaitNodeWithTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitNodeGone(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun wardrobeLayerPickerSheetFiltersOffMainThreadOnLoadSearchAndInventoryUpdate() {
        val host = createHost("async_wardrobe_picker_test")
        val rootId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val neonShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = clothingId,
            name = "Neon Jacket",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.JACKET.code,
        )
        val velvetShirt = InventoryItem(
            id = UUID.randomUUID(),
            parentId = clothingId,
            name = "Velvet Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHIRT.code,
        )
        val initialInv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            ),
            items = mapOf(clothingId to listOf(neonShirt, velvetShirt)),
            loaded = setOf(rootId, clothingId),
        )
        setInventory(host, initialInv)

        val mainThreadName = Looper.getMainLooper().thread.name
        val worker = RecordingWorkerDispatcher("wardrobe-ui-worker")
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    WardrobeLayerPickerSheet(
                        host = host,
                        initialSlot = null,
                        initialCategory = LayerManagerCategory.ALL,
                        wornWearableIds = emptySet(),
                        attachedIds = emptySet(),
                        onWearItem = { _, _ -> },
                        onDismiss = {},
                        filterDispatcher = worker,
                    )
                }
            }

            awaitNodeWithTag("bom_pick_add_${neonShirt.id}")
            awaitNodeWithTag("bom_pick_add_${velvetShirt.id}")
            assertTrue(worker.dispatchedThreadNames.isNotEmpty())
            assertTrue(worker.dispatchedThreadNames.all { it == "wardrobe-ui-worker" && it != mainThreadName })

            val dispatchesAfterInitialLoad = worker.dispatchedThreadNames.size
            composeRule.onNodeWithTag("bom_wardrobe_search").performTextInput("Velvet")
            awaitNodeGone("bom_pick_add_${neonShirt.id}")
            val _ = composeRule.onNodeWithTag("bom_pick_add_${velvetShirt.id}").assertIsDisplayed()
            assertTrue(worker.dispatchedThreadNames.size > dispatchesAfterInitialLoad)

            // Live inventory update matching current search query triggers another worker pass.
            val dispatchesAfterSearch = worker.dispatchedThreadNames.size
            val velvetCoat = InventoryItem(
                id = UUID.randomUUID(),
                parentId = clothingId,
                name = "Velvet Coat",
                assetType = 5,
                invType = 18,
                description = "",
                assetId = UUID.randomUUID(),
                flags = WearableType.JACKET.code,
            )
            setInventory(
                host,
                initialInv.copy(items = mapOf(clothingId to listOf(neonShirt, velvetShirt, velvetCoat))),
            )
            awaitNodeWithTag("bom_pick_add_${velvetCoat.id}")
            assertTrue(worker.dispatchedThreadNames.size > dispatchesAfterSearch)
            assertTrue(worker.dispatchedThreadNames.all { it == "wardrobe-ui-worker" && it != mainThreadName })
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun profileTexturePickerFiltersOffMainThreadOnLoadSearchAndInventoryUpdate() {
        val host = createHost("async_profile_texture_picker_test")
        val rootId = UUID.randomUUID()
        val texturesId = UUID.randomUUID()
        val portraitA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = texturesId,
            name = "Aurora Portrait",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "sky",
            assetId = UUID.randomUUID(),
        )
        val portraitB = InventoryItem(
            id = UUID.randomUUID(),
            parentId = texturesId,
            name = "Harbor Snapshot",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "sea",
            assetId = UUID.randomUUID(),
        )
        val initialInv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                texturesId to InventoryFolder(texturesId, rootId, "Textures", 0, 1),
            ),
            items = mapOf(texturesId to listOf(portraitA, portraitB)),
            loaded = setOf(rootId, texturesId),
        )
        setInventory(host, initialInv)

        val mainThreadName = Looper.getMainLooper().thread.name
        val worker = RecordingWorkerDispatcher("profile-texture-ui-worker")
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    InventoryTexturePickerDialog(
                        host = host,
                        slot = ProfilePortraitSlot.SECOND_LIFE,
                        onSelectTexture = {},
                        onDismiss = {},
                        filterDispatcher = worker,
                    )
                }
            }

            awaitNodeWithTag("profile_texture_picker_item_${portraitA.id}")
            awaitNodeWithTag("profile_texture_picker_item_${portraitB.id}")
            assertTrue(worker.dispatchedThreadNames.isNotEmpty())
            assertTrue(worker.dispatchedThreadNames.all { it == "profile-texture-ui-worker" && it != mainThreadName })

            val dispatchesAfterInitialLoad = worker.dispatchedThreadNames.size
            composeRule.onNodeWithTag("profile_texture_picker_search").performTextInput("Harbor")
            awaitNodeGone("profile_texture_picker_item_${portraitA.id}")
            val _ = composeRule.onNodeWithTag("profile_texture_picker_item_${portraitB.id}").assertIsDisplayed()
            assertTrue(worker.dispatchedThreadNames.size > dispatchesAfterInitialLoad)

            val dispatchesAfterSearch = worker.dispatchedThreadNames.size
            val portraitC = InventoryItem(
                id = UUID.randomUUID(),
                parentId = texturesId,
                name = "Harbor Dawn",
                assetType = InventoryActionLogic.ASSET_TEXTURE,
                invType = 0,
                description = "dawn",
                assetId = UUID.randomUUID(),
            )
            setInventory(
                host,
                initialInv.copy(items = mapOf(texturesId to listOf(portraitA, portraitB, portraitC))),
            )
            awaitNodeWithTag("profile_texture_picker_item_${portraitC.id}")
            assertTrue(worker.dispatchedThreadNames.size > dispatchesAfterSearch)
            assertTrue(worker.dispatchedThreadNames.all { it == "profile-texture-ui-worker" && it != mainThreadName })
        } finally {
            worker.shutdown()
        }
    }

    @Test
    fun myEnvironmentsPickerSheetFiltersOffMainThreadOnLoadSearchAndInventoryUpdate() {
        val host = createHost("async_environments_picker_test")
        val rootId = UUID.randomUUID()
        val settingsId = UUID.randomUUID()
        val alpineSky = InventoryItem(
            id = UUID.randomUUID(),
            parentId = settingsId,
            name = "Alpine Sunset",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "mountain",
            assetId = UUID.randomUUID(),
            flags = 0,
        )
        val lagoonWater = InventoryItem(
            id = UUID.randomUUID(),
            parentId = settingsId,
            name = "Deep Lagoon",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "ocean",
            assetId = UUID.randomUUID(),
            flags = 1,
        )
        val initialInv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                settingsId to InventoryFolder(settingsId, rootId, "Settings", 56, 1),
            ),
            items = mapOf(settingsId to listOf(alpineSky, lagoonWater)),
            loaded = setOf(rootId, settingsId),
        )
        setInventory(host, initialInv)

        val mainThreadName = Looper.getMainLooper().thread.name
        val worker = RecordingWorkerDispatcher("environments-ui-worker")
        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    MyEnvironmentsPickerSheet(
                        host = host,
                        onDismiss = {},
                        filterDispatcher = worker,
                    )
                }
            }

            awaitNodeWithTag("my_environments_item_${alpineSky.id}")
            awaitNodeWithTag("my_environments_item_${lagoonWater.id}")
            assertTrue(worker.dispatchedThreadNames.isNotEmpty())
            assertTrue(worker.dispatchedThreadNames.all { it == "environments-ui-worker" && it != mainThreadName })

            val dispatchesAfterInitialLoad = worker.dispatchedThreadNames.size
            composeRule.onNodeWithTag("my_environments_search").performTextInput("Lagoon")
            awaitNodeGone("my_environments_item_${alpineSky.id}")
            val _ = composeRule.onNodeWithTag("my_environments_item_${lagoonWater.id}").assertIsDisplayed()
            assertTrue(worker.dispatchedThreadNames.size > dispatchesAfterInitialLoad)

            val dispatchesAfterSearch = worker.dispatchedThreadNames.size
            val lagoonTwilight = InventoryItem(
                id = UUID.randomUUID(),
                parentId = settingsId,
                name = "Lagoon Twilight",
                assetType = InventoryActionLogic.ASSET_SETTINGS,
                invType = 25,
                description = "twilight",
                assetId = UUID.randomUUID(),
                flags = 0,
            )
            setInventory(
                host,
                initialInv.copy(items = mapOf(settingsId to listOf(alpineSky, lagoonWater, lagoonTwilight))),
            )
            awaitNodeWithTag("my_environments_item_${lagoonTwilight.id}")
            assertTrue(worker.dispatchedThreadNames.size > dispatchesAfterSearch)
            assertTrue(worker.dispatchedThreadNames.all { it == "environments-ui-worker" && it != mainThreadName })
        } finally {
            worker.shutdown()
        }
    }
}
