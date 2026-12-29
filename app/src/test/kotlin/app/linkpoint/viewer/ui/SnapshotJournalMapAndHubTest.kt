package app.linkpoint.viewer.ui

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.data.SnapshotJournalEntry
import app.linkpoint.viewer.data.SnapshotJournalStore
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.SavedMediaStoreSnapshot
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class SnapshotJournalMapAndHubTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun groupByRegionCombinesMultiplePhotosAndSkipsRedactedEntries() {
        val e1 = SnapshotJournalEntry(
            id = UUID.randomUUID(),
            contentUri = "content://media/1",
            fileName = "a.jpg",
            format = "JPEG",
            is360Panorama = false,
            capturedAtEpochMs = 1_000L,
            regionName = "Ahern",
            x = 100,
            y = 110,
            z = 25,
            gridX = 1000,
            gridY = 1000,
            slurl = "https://maps.secondlife.com/secondlife/Ahern/100/110/25",
        )
        val e2 = SnapshotJournalEntry(
            id = UUID.randomUUID(),
            contentUri = "content://media/2",
            fileName = "b.jpg",
            format = "JPEG",
            is360Panorama = true,
            capturedAtEpochMs = 2_000L,
            regionName = "Ahern",
            x = 200,
            y = 210,
            z = 30,
            gridX = 1000,
            gridY = 1000,
            slurl = "https://maps.secondlife.com/secondlife/Ahern/200/210/30",
        )
        val redacted = SnapshotJournalEntry(
            id = UUID.randomUUID(),
            contentUri = "content://media/3",
            fileName = "private.jpg",
            format = "JPEG",
            is360Panorama = false,
            capturedAtEpochMs = 3_000L,
        )

        val pins = WorldMapPhotoMemoryLogic.groupByRegion(listOf(e1, e2, redacted))
        assertEquals(1, pins.size)
        val pin = pins.single()
        assertEquals("Ahern", pin.regionName)
        assertEquals(2, pin.entries.size)
        // Newest entry supplies representative coordinates
        assertEquals(e2.id, pin.entries.first().id)
        assertEquals(200, pin.representativeX)
        assertEquals(210, pin.representativeY)

        val viewport = WorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 128f)
        val expectedPt = viewport.gridToScreen(1000f + 200f / 256f, 1000f + 210f / 256f, 400f, 400f)
        val hit = WorldMapPhotoMemoryLogic.hitTestPin(
            tapX = expectedPt.x + 4f,
            tapY = expectedPt.y - 3f,
            widthPx = 400f,
            heightPx = 400f,
            viewport = viewport,
            pins = pins,
            hitRadiusPx = 28f,
        )
        assertEquals(pin, hit)

        val miss = WorldMapPhotoMemoryLogic.hitTestPin(
            tapX = expectedPt.x + 100f,
            tapY = expectedPt.y + 100f,
            widthPx = 400f,
            heightPx = 400f,
            viewport = viewport,
            pins = pins,
            hitRadiusPx = 28f,
        )
        assertNull(miss)
    }

    @Test
    fun offlineHubJournalLogicConvertsGeoTaggedEntryAndFiltersAndGroups() {
        val geo = SnapshotJournalEntry(
            id = UUID.randomUUID(),
            contentUri = "content://media/10",
            fileName = "geo.jpg",
            format = "JPEG",
            is360Panorama = false,
            capturedAtEpochMs = 5_000L,
            regionName = "Da Boom",
            parcelName = "Central Park",
            x = 128,
            y = 64,
            z = 24,
            gridX = 1000,
            gridY = 1000,
            slurl = "https://maps.secondlife.com/secondlife/Da%20Boom/128/64/24",
        )
        val redacted = SnapshotJournalEntry(
            id = UUID.randomUUID(),
            contentUri = "content://media/11",
            fileName = "secret.jpg",
            format = "PNG",
            is360Panorama = false,
            capturedAtEpochMs = 6_000L,
        )

        val item = OfflineCompanionHubLogic.journalEntryToOfflineLandmarkItem(geo)
        assertNotNull(item)
        assertEquals("Da Boom", item?.regionName)
        assertEquals("Central Park", item?.title)
        assertEquals(128, item?.x)
        assertEquals(64, item?.y)
        assertEquals(24, item?.z)
        assertTrue(item?.startLocationUri?.startsWith("uri:") == true)
        assertNull(OfflineCompanionHubLogic.journalEntryToOfflineLandmarkItem(redacted))

        val filtered = OfflineCompanionHubLogic.filterJournalEntries(listOf(geo, redacted), "boom")
        assertEquals(listOf(geo), filtered)

        val groups = OfflineCompanionHubLogic.groupJournalEntriesByRegion(listOf(geo, redacted))
        assertEquals(2, groups.size)
        assertNull(groups[0].regionName)
        assertEquals("Da Boom", groups[1].regionName)
    }

    @Test
    fun offlineHubJournalTabIsolatesAccountsAndTriggersConnectAndTeleport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val _ = host.snapshotJournalStore.clearAllGrids()

        val aliceScope = host.prefs.canonicalAccountScope("agni", "Alice Resident")
        val bobScope = host.prefs.canonicalAccountScope("agni", "Bob Resident")
        host.savedAccounts.value = listOf(
            SavedAccountProfile(gridKey = "agni", residentName = "Alice Resident", gridLabel = "Second Life"),
            SavedAccountProfile(gridKey = "agni", residentName = "Bob Resident", gridLabel = "Second Life"),
        )

        val aliceEntry = host.snapshotJournalStore.recordSnapshotWithThumbnailBytes(
            accountScope = aliceScope,
            saved = SavedMediaStoreSnapshot("alice_pic.jpg", Uri.parse("content://media/external/images/media/101")),
            format = SnapshotFormat.JPEG,
            is360Panorama = false,
            metadata = SnapshotMetadata(
                regionName = "Ahern",
                parcelName = "Alice Spot",
                x = 128,
                y = 128,
                z = 25,
                gridX = 1000,
                gridY = 1000,
                includeLocation = true,
                capturedAt = Instant.ofEpochMilli(1_700_000_000_000L),
            ),
            thumbnailWebpBytes = null,
        )
        val _ = host.snapshotJournalStore.recordSnapshotWithThumbnailBytes(
            accountScope = bobScope,
            saved = SavedMediaStoreSnapshot("bob_pic.jpg", Uri.parse("content://media/external/images/media/102")),
            format = SnapshotFormat.JPEG,
            is360Panorama = false,
            metadata = SnapshotMetadata(
                regionName = "Morris",
                x = 50,
                y = 60,
                z = 22,
                gridX = 1001,
                gridY = 1000,
                includeLocation = true,
                capturedAt = Instant.ofEpochMilli(1_700_000_000_000L),
            ),
            thumbnailWebpBytes = null,
        )

        var handedOffAccount: OfflineHubAccountOption? = null
        var handedOffItem: OfflineLandmarkItem? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OfflineCompanionHubScreen(
                    host = host,
                    currentGridKey = "agni",
                    currentResidentName = "Alice Resident",
                    onConnectAndTeleport = { account, item ->
                        handedOffAccount = account
                        handedOffItem = item
                    },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_hub_tab_journal")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("offline_hub_journal_card_${aliceEntry.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("offline_hub_journal_connect_teleport_${aliceEntry.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals("Alice Resident", handedOffAccount?.residentName)
        assertEquals("Ahern", handedOffItem?.regionName)
        assertEquals(128, handedOffItem?.x)
        assertEquals(128, handedOffItem?.y)
        assertEquals(25, handedOffItem?.z)

        val _ = host.snapshotJournalStore.clearAllGrids()
    }

    @Test
    fun worldMapPhotoMemorySheetDisplaysRegionAndInvokesTeleport() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val store = SnapshotJournalStore(app.filesDir.resolve("test_map_pin_sheet"))
        val _ = store.clearAllGrids()
        val scope = "agni_map_test"
        val entry = store.recordSnapshotWithThumbnailBytes(
            accountScope = scope,
            saved = SavedMediaStoreSnapshot("map_snap.jpg", Uri.parse("content://media/external/images/media/201")),
            format = SnapshotFormat.JPEG,
            is360Panorama = false,
            metadata = SnapshotMetadata(
                regionName = "Ahern",
                x = 140,
                y = 90,
                z = 26,
                gridX = 1000,
                gridY = 1000,
                includeLocation = true,
                capturedAt = Instant.ofEpochMilli(1_700_000_000_000L),
            ),
            thumbnailWebpBytes = null,
        )
        val pin = WorldMapPhotoMemoryLogic.groupByRegion(listOf(entry)).single()
        var teleportedEntry: SnapshotJournalEntry? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMapPhotoMemorySheet(
                    pin = pin,
                    accountScope = scope,
                    journalStore = store,
                    onTeleport = { teleportedEntry = it },
                    onCopySlurl = {},
                    onRemoveEntry = {},
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_map_photo_memory_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_map_photo_memory_region").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("world_map_photo_memory_teleport")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(entry.id, teleportedEntry?.id)
        val _ = store.clearAllGrids()
    }
}
