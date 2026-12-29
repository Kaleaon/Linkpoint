package app.linkpoint.viewer.ui

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.MapItemInfo
import app.linkpoint.core.net.MapItemType
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.world.SnapshotFormat
import app.linkpoint.viewer.world.SnapshotResolution
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose tests verifying 48dp touch target floors on
 * `shared_media_scrubber`, `map_jump_grid_button`, `parcel_resident_suggestion`,
 * `WorldMapSimInfoCard` item rows, `world_chat_toast_item`, and font-scale growth on
 * `snapshot_preview_retake`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w412dp-h915dp")
class TouchFloorAndFontScaleComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sharedMediaScrubberMeets48DpTouchFloor() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val entry = MediaEntry(
            homeUrl = "https://example.com/sample.mp4",
            currentUrl = "https://example.com/sample.mp4",
            controls = SharedMediaLogic.CONTROLS_STANDARD,
            permsControl = ObjectMediaPlayback.PERM_ALL,
        )
        val obj = SimObject(
            localId = 2001L,
            fullId = UUID(0x2001L, 0x3003L),
            mediaEntries = listOf(entry),
        )
        val hit = PickHit(
            obj = obj,
            distance = 4.0f,
            worldPoint = Vec3(128f, 128f, 25f),
            localPoint = Vec3.ZERO,
            faceIndex = 0,
            uv = Vec3(0.5f, 0.5f, 0f),
            isAvatar = false,
            fullId = obj.fullId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                SharedMediaSheet(
                    host = app.host,
                    hit = hit,
                    initialFaceIndex = 0,
                    onFocusCamera = {},
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("shared_media_scrubber")
            .assertExists()
            .assertHeightIsAtLeast(48.dp)
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun mapJumpGridButtonMeets48DpTouchFloor() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val regionField = app.host.session.javaClass.getDeclaredField("_region")
        regionField.isAccessible = true
        (regionField.get(app.host.session) as MutableStateFlow<RegionInfo?>).value = RegionInfo(
            name = "Ahern",
            access = 13,
            handle = MapTiles.regionHandle(1000, 1000),
            waterHeight = 20f,
        )
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                    MapScreen(host = app.host)
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("map_jump_grid_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun worldMapSimInfoCardItemRowsMeet48DpTouchFloor() {
        val regionHandle = MapTiles.regionHandle(1000, 1000)
        val item = MapItemInfo(
            itemType = MapItemType.TELEHUB,
            globalX = 1000L * 256L + 128L,
            globalY = 1000L * 256L + 128L,
            id = UUID.randomUUID(),
            extra = 0,
            extra2 = 0,
            name = "Central Telehub",
        )
        val snapshot = WorldMapSimInfoSnapshot(
            regionName = "Ahern",
            gridX = 1000,
            gridY = 1000,
            localX = 128f,
            localY = 128f,
            localZ = 25f,
            regionHandle = regionHandle,
            isCurrentRegion = false,
            isOnline = true,
            access = 13,
            maturityLabel = "General",
            residentCount = 4,
            waterHeightLabel = "20 m",
            regionFlags = listOf("Direct TP"),
            agentDots = emptyList(),
            mapItems = listOf(item),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                WorldMapSimInfoCard(
                    snapshot = snapshot,
                    isBeaconActive = false,
                    onTeleport = {},
                    onToggleBeacon = {},
                    onCopySlurl = {},
                    onRefreshInfo = {},
                    onSelectMapItem = {},
                )
            }
        }

        val _ = composeRule.onNodeWithText("Central Telehub")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun worldChatToastItemMeets48DpTouchFloor() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val chatField = app.host.session.javaClass.getDeclaredField("_chat")
        chatField.isAccessible = true
        val chatFlow = chatField.get(app.host.session) as MutableStateFlow<List<ChatEntry>>
        chatFlow.value = emptyList()
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                    WorldChatBar(
                        host = app.host,
                        focusRequester = remember { FocusRequester() },
                        onOpenFullChat = {},
                        feedExpanded = false,
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        chatFlow.value = listOf(
            ChatEntry(
                id = 42L,
                kind = ChatKind.LOCAL,
                fromId = null,
                fromName = "Alice",
                text = "Hi",
                timestampMs = 1_000L,
            ),
        )
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("world_chat_toast_item_42")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun parcelResidentSuggestionMeets48DpTouchFloor() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val ownerId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val friendId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        val parcel = ParcelInfo(
            localId = 15,
            name = "Touch Floor Parcel",
            description = "Parcel suggestion height test",
            areaSqm = 512,
            ownerId = ownerId,
            musicUrl = "",
            mediaUrl = "",
            totalPrims = 4,
            maxPrims = 120,
        )

        val parcelField = host.session.javaClass.getDeclaredField("_parcel")
        parcelField.isAccessible = true
        (parcelField.get(host.session) as MutableStateFlow<ParcelInfo?>).value = parcel

        val agentField = host.session.javaClass.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(host.session, ownerId)

        val friendsField = host.session.javaClass.getDeclaredField("_friends")
        friendsField.isAccessible = true
        (friendsField.get(host.session) as MutableStateFlow<List<Friend>>).value = listOf(
            Friend(
                id = friendId,
                name = "Avery Resident",
                online = true,
                rightsGiven = 0,
                rightsHas = 0,
            ),
        )

        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                ParcelAdminScreen(host = host)
            }
        }

        composeRule.onNodeWithTag("parcel_resident_search_input")
            .performScrollTo()
            .performTextInput("Avery")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("parcel_resident_suggestion_$friendId")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun snapshotPreviewRetakeMeets48DpFloorAtDefaultFontScale() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sampleBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                    SnapshotPreviewSheet(
                        host = app.host,
                        rawBitmap = sampleBitmap,
                        selectedFormat = SnapshotFormat.PNG,
                        selectedResolution = SnapshotResolution.HD_1080P,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val normalBounds = composeRule.onNodeWithTag("snapshot_preview_retake").getUnclippedBoundsInRoot()
        assertTrue(
            "snapshot_preview_retake at 1.0x font scale must be >= 48dp (was ${normalBounds.height})",
            normalBounds.height >= 48.dp,
        )
    }

    @Test
    @Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w412dp-h915dp", fontScale = 2.0f)
    fun snapshotPreviewRetakeExpandsAbove48DpAt200PercentFontScale() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sampleBitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)

        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    SnapshotPreviewSheet(
                        host = app.host,
                        rawBitmap = sampleBitmap,
                        selectedFormat = SnapshotFormat.PNG,
                        selectedResolution = SnapshotResolution.HD_1080P,
                        hideHudBeforeCapture = false,
                        retaking = false,
                        onSelectFormat = {},
                        onSelectResolution = {},
                        onHideHudBeforeCaptureChange = {},
                        onRetake = {},
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val scaledBounds = composeRule.onNodeWithTag("snapshot_preview_retake").getUnclippedBoundsInRoot()
        assertTrue(
            "snapshot_preview_retake at 2.0x font scale must expand above 48dp (was ${scaledBounds.height})",
            scaledBounds.height > 48.dp,
        )
    }
}
