package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class RadarPolarScopeAndInlineActionsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    @Test
    fun sqrtPolarProjectionSeparatesWhisperChatAndShoutRingsAndCentersCornerResident() {
        val w = 300f
        val h = 300f
        val cx = w / 2f
        val cy = h / 2f

        val whisperRing = RadarAccessibility.polarRingRadiusPx(RadarAccessibility.WHISPER_RANGE_METERS, w, h)
        val chatRing = RadarAccessibility.polarRingRadiusPx(RadarAccessibility.SAY_RANGE_METERS, w, h)
        val shoutRing = RadarAccessibility.polarRingRadiusPx(RadarAccessibility.SHOUT_RANGE_METERS, w, h)
        assertTrue(whisperRing > 0f)
        assertTrue(whisperRing < chatRing)
        assertTrue(chatRing < shoutRing)

        // Resident standing at region corner (2, 2) stays centered with zero clipping.
        val selfX = 2f
        val selfY = 2f
        val selfOffset = RadarAccessibility.polarCoordsToCanvasOffset(selfX, selfY, selfX, selfY, w, h)
        assertEquals(cx, selfOffset.x, 0.01f)
        assertEquals(cy, selfOffset.y, 0.01f)

        // Targets at 5m, 15m, and 80m east fall strictly inside Whisper, Chat, and Shout bands.
        val p5 = RadarAccessibility.polarCoordsToCanvasOffset(selfX + 5f, selfY, selfX, selfY, w, h)
        val p15 = RadarAccessibility.polarCoordsToCanvasOffset(selfX + 15f, selfY, selfX, selfY, w, h)
        val p80 = RadarAccessibility.polarCoordsToCanvasOffset(selfX + 80f, selfY, selfX, selfY, w, h)
        val r5 = hypot(p5.x - cx, p5.y - cy)
        val r15 = hypot(p15.x - cx, p15.y - cy)
        val r80 = hypot(p80.x - cx, p80.y - cy)

        assertTrue("5m target should lie inside Whisper 10m ring", r5 > 0f && r5 < whisperRing)
        assertTrue("15m target should lie between Whisper 10m and Chat 20m rings", r15 > whisperRing && r15 < chatRing)
        assertTrue("80m target should lie between Chat 20m and Shout 100m rings", r80 > chatRing && r80 < shoutRing)
        assertTrue("Corner-relative blips must stay within canvas bounds", p80.x in 0f..w && p80.y in 0f..h)

        // Beyond 100m clamps to outer perimeter
        val p220 = RadarAccessibility.polarCoordsToCanvasOffset(selfX + 220f, selfY, selfX, selfY, w, h)
        val r220 = hypot(p220.x - cx, p220.y - cy)
        assertEquals(shoutRing, r220, 0.05f)
    }

    @Test
    fun distanceBandClassificationCoversAllFourBands() {
        assertEquals(RadarDistanceBand.WHISPER, RadarAccessibility.classifyDistanceBand(0f))
        assertEquals(RadarDistanceBand.WHISPER, RadarAccessibility.classifyDistanceBand(10f))
        assertEquals(RadarDistanceBand.CHAT, RadarAccessibility.classifyDistanceBand(10.1f))
        assertEquals(RadarDistanceBand.CHAT, RadarAccessibility.classifyDistanceBand(20f))
        assertEquals(RadarDistanceBand.SHOUT, RadarAccessibility.classifyDistanceBand(20.1f))
        assertEquals(RadarDistanceBand.SHOUT, RadarAccessibility.classifyDistanceBand(100f))
        assertEquals(RadarDistanceBand.OUT_OF_RANGE, RadarAccessibility.classifyDistanceBand(100.5f))
        assertEquals(RadarDistanceBand.OUT_OF_RANGE, RadarAccessibility.classifyDistanceBand(Float.POSITIVE_INFINITY))
    }

    @Test
    fun objectModePolarHitTestingAndSemanticsSelectObjectsWithoutAvatarFallback() {
        val w = 300f
        val h = 300f
        val selfX = 128f
        val selfY = 128f
        val nearObj = AreaSearchItem(
            localId = 101L,
            fullId = UUID(0L, 101L),
            name = "Crystal Obelisk",
            hoverText = null,
            ownerName = "Builder",
            isAvatar = false,
            isAttachment = false,
            isScripted = true,
            isLight = false,
            worldPos = Vec3(128f, 143f, 26f),
            distanceMeters = 15f,
        )
        val farObj = nearObj.copy(
            localId = 202L,
            fullId = UUID(0L, 202L),
            name = "Far Archway",
            worldPos = Vec3(198f, 128f, 26f),
            distanceMeters = 70f,
        )

        val expectedOffset = RadarAccessibility.polarCoordsToCanvasOffset(
            nearObj.worldPos.x,
            nearObj.worldPos.y,
            selfX,
            selfY,
            w,
            h,
        )
        val hit = RadarAccessibility.hitTestObjectOnCanvas(
            tapX = expectedOffset.x + 1f,
            tapY = expectedOffset.y - 1f,
            selfX = selfX,
            selfY = selfY,
            canvasWidth = w,
            canvasHeight = h,
            nearbyObjects = listOf(nearObj, farObj),
            hitRadiusPx = 22f,
        )
        assertNotNull(hit)
        assertEquals(101L, hit?.localId)

        val miss = RadarAccessibility.hitTestObjectOnCanvas(
            tapX = w / 2f,
            tapY = h / 2f,
            selfX = selfX,
            selfY = selfY,
            canvasWidth = w,
            canvasHeight = h,
            nearbyObjects = listOf(nearObj, farObj),
            hitRadiusPx = 20f,
        )
        assertNull(miss)

        val summary = RadarAccessibility.summarizeRadarObjects(
            nearbyObjects = listOf(nearObj, farObj),
            selfPosition = floatArrayOf(selfX, selfY, 25f),
        )
        assertTrue(summary is UiText.StringResource)
        val summaryRes = summary as UiText.StringResource
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.social_radar_objects_nearby, 2, 2),
            summaryRes.args.firstOrNull(),
        )

        var selectedObjectId: Long? = null
        val sem = RadarAccessibility.buildRadarCanvasSemantics(
            summary = "Object radar: 2 objects nearby",
            nearestAvatar = null,
            tapToTeleportMode = true,
            hideNames = false,
            onSelectNearest = null,
            onActivateCenter = { error("Object mode must not expose region center teleport/walk action") },
            isObjectMode = true,
            nearestObject = nearObj,
            onSelectNearestObject = { selectedObjectId = it.localId },
        )
        val config = androidx.compose.ui.semantics.SemanticsConfiguration().apply(sem)
        val actions = config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
        assertEquals(1, actions.size)
        assertTrue(actions.first().label.contains("Crystal Obelisk"))
        assertFalse(actions.any { it.label.contains("Teleport", ignoreCase = true) })
        assertTrue(actions.first().action())
        assertEquals(101L, selectedObjectId)
    }

    @Test
    fun avatarRowTapExpandsEverydayActionsAndModerationToggleRevealsGatedModerationBar() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val targetId = UUID(0L, 4242L)
        val farId = UUID(0L, 4243L)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(targetId, "Maya Vance", x = 132, y = 132, z = 28, distance = 6.0),
                NearbyAvatar(farId, "Alex Resident", x = 160, y = 128, z = 25, distance = 32.0),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(420.dp).height(840.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_ring_legend").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_nearest_readout").assertIsDisplayed()

        // Before tapping, neither everyday inline actions nor moderation bar are expanded.
        composeRule.onNodeWithTag("radar_selected_action_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("radar_moderation_bar_$targetId").assertDoesNotExist()

        // Tapping the avatar row expands everyday actions only.
        val _ = composeRule.onNodeWithTag("radar_row_$targetId").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_selected_action_bar").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_profile").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_im").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_track").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_teleport").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_offer").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("radar_moderation_bar_$targetId").assertDoesNotExist()

        // Activating the accessible moderation toggle reveals the red-accented moderation bar.
        val _ = composeRule.onNodeWithTag("radar_moderation_toggle_$targetId").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_moderation_bar_$targetId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_block").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_derender").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_action_report_abuse").performScrollTo().assertIsDisplayed()

        // Land moderation actions are gated disabled when disconnected / lacking parcel permissions.
        val _ = composeRule.onNodeWithTag("radar_action_freeze").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("radar_action_eject").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("radar_action_ban").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun objectModeRowExpandsObjectActionsAndModerationBar() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val objLocalId = 777L
        val objFullId = UUID(0L, 777L)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        app.host.session.scene.putForTest(
            SimObject(
                localId = objLocalId,
                fullId = objFullId,
                pcode = PCode.PRIM,
                position = Vec3(136f, 128f, 27f),
                text = "Hover Beacon",
            ),
        )

        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "object")
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(420.dp).height(840.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("radar_object_row_$objLocalId").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }

        // Tap object row to expand inline everyday object actions.
        val _ = composeRule.onNodeWithTag("radar_object_row_$objLocalId").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_object_inspect_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_touch_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_derender_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_track_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_focus_$objLocalId").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("radar_object_moderation_bar_$objLocalId").assertDoesNotExist()

        // Reveal object moderation bar.
        val _ = composeRule.onNodeWithTag("radar_object_moderation_toggle_$objLocalId").performScrollTo().performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_object_moderation_bar_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_return_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_mute_owner_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_block_$objLocalId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_object_report_$objLocalId").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w420dp-h900dp")
    fun avatarSearchFilterChipsEmptyStateAndPolarScopeUnfilteredWorkEndToEnd() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val nearFriendId = UUID(0L, 5001L)
        val farFriendId = UUID(0L, 5002L)
        val skyStrangerId = UUID(0L, 5003L)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(
                Friend(id = nearFriendId, name = "Maya Vance", online = true, rightsGiven = 0, rightsHas = 0),
                Friend(id = farFriendId, name = "Liam Brooks", online = true, rightsGiven = 0, rightsHas = 0),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(nearFriendId, "Maya Vance", x = 134, y = 128, z = 26, distance = 6.0),
                NearbyAvatar(skyStrangerId, "Sky Walker", x = 138, y = 128, z = 65, distance = 10.0),
                NearbyAvatar(farFriendId, "Liam Brooks", x = 178, y = 128, z = 25, distance = 50.0),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(420.dp).height(900.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        // Touch targets meet >= 48dp requirement.
        val _ = composeRule.onNodeWithTag("radar_filter_all").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("radar_filter_chat").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("radar_filter_friends").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("radar_filter_same_altitude").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("radar_sort_chip").assertHeightIsAtLeast(48.dp)

        // Search filters case-insensitively and updates census header with filtered vs total count.
        composeRule.onNodeWithTag("radar_search_input").performTextInput("liam")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("1 of 3", substring = true)
        val _ = composeRule.onNodeWithTag("radar_row_$farFriendId").assertIsDisplayed()
        composeRule.onNodeWithTag("radar_row_$nearFriendId").assertDoesNotExist()
        // Polar scope remains bound to unfiltered nearby data (nearest target is still Maya at 6m, not Liam at 50m).
        val _ = composeRule.onNodeWithText("nearest 6m", substring = true).assertIsDisplayed()

        // Clear search button has >= 48dp target and restores all rows.
        val _ = composeRule.onNodeWithTag("radar_search_clear").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_row_$nearFriendId").assertIsDisplayed()

        // Chat <=20m filter excludes Liam (50m).
        val _ = composeRule.onNodeWithTag("radar_filter_chat").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("2 of 3", substring = true)
        composeRule.onNodeWithTag("radar_row_$farFriendId").assertDoesNotExist()

        // Friends filter keeps Maya and Liam, excludes Sky Walker.
        val _ = composeRule.onNodeWithTag("radar_filter_friends").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("2 of 3", substring = true)
        composeRule.onNodeWithTag("radar_row_$skyStrangerId").assertDoesNotExist()

        // Same Altitude filter excludes Sky Walker (z=65 vs self z=25).
        val _ = composeRule.onNodeWithTag("radar_filter_same_altitude").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("2 of 3", substring = true)
        composeRule.onNodeWithTag("radar_row_$skyStrangerId").assertDoesNotExist()

        // Zero-match query shows dedicated empty state with Clear filters button.
        composeRule.onNodeWithTag("radar_search_input").performTextInput("nomatchxyz")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_filtered_empty").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_clear_filters_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("radar_filtered_empty").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("3 avatars", substring = true)

        // Switching to object mode and back resets search/filter/sort state cleanly.
        composeRule.onNodeWithTag("radar_search_input").performTextInput("liam")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("1 of 3", substring = true)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "object")
        composeRule.waitForIdle()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("3 avatars", substring = true)
    }

    @Test
    @Config(qualifiers = "w720dp-h900dp")
    fun avatarSortMenuReordersImmediatelyEvenWhenFreezeOrderIsEnabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val zedId = UUID(0L, 6001L)
        val alphaFriendId = UUID(0L, 6002L)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(Friend(id = alphaFriendId, name = "Alpha Friend", online = true, rightsGiven = 0, rightsHas = 0)),
        )
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(zedId, "Zed Close", x = 132, y = 128, z = 25, distance = 4.0),
                NearbyAvatar(alphaFriendId, "Alpha Friend", x = 168, y = 128, z = 25, distance = 40.0),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(720.dp).height(840.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        // Enable Freeze Order while default Distance sort puts Zed above Alpha.
        val _ = composeRule.onNodeWithTag("radar_toggle_freeze_order").performClick()
        composeRule.waitForIdle()
        val zedBeforeTop = composeRule.onNodeWithTag("radar_row_$zedId").fetchSemanticsNode().boundsInRoot.top
        val alphaBeforeTop = composeRule.onNodeWithTag("radar_row_$alphaFriendId").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Zed (4m) should appear above Alpha (40m) under Distance sort", zedBeforeTop < alphaBeforeTop)

        // Switch sort to Friends first while Freeze Order is active: reorder applies immediately.
        val _ = composeRule.onNodeWithTag("radar_sort_chip").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_sort_option_friends_first")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val zedAfterTop = composeRule.onNodeWithTag("radar_row_$zedId").fetchSemanticsNode().boundsInRoot.top
        val alphaAfterTop = composeRule.onNodeWithTag("radar_row_$alphaFriendId").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Alpha Friend should move above Zed immediately when sort changes even while frozen", alphaAfterTop < zedAfterTop)
    }

    @Test
    @Config(qualifiers = "w720dp-h900dp")
    fun objectModeSearchFilterChipsAndSortMenuWorkEndToEnd() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val scriptedId = 801L
        val lightId = 802L
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        app.host.session.scene.putForTest(
            SimObject(
                localId = scriptedId,
                fullId = UUID(0L, scriptedId),
                pcode = PCode.PRIM,
                position = Vec3(134f, 128f, 45f),
                text = "Zebra Vendor",
                updateFlags = 0x00000004L, // FLAG_SCRIPTED
            ),
        )
        app.host.session.scene.putForTest(
            SimObject(
                localId = lightId,
                fullId = UUID(0L, lightId),
                pcode = PCode.PRIM,
                position = Vec3(158f, 128f, 25f),
                text = "Alpha Lantern",
                light = LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0.06f),
            ),
        )

        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "object")
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(720.dp).height(840.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("radar_object_row_$scriptedId").fetchSemanticsNode()
                val _ = composeRule.onNodeWithTag("radar_object_row_$lightId").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }

        // Scripted chip filters to Zebra Vendor only.
        val _ = composeRule.onNodeWithTag("radar_object_filter_scripted").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("radar_object_row_$lightId").assertDoesNotExist()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("radar_object_row_$scriptedId").assertIsDisplayed()

        // Lights chip filters to Alpha Lantern only.
        val _ = composeRule.onNodeWithTag("radar_object_filter_lights").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("radar_object_row_$scriptedId").assertDoesNotExist()
                val _ = composeRule.onNodeWithTag("radar_object_row_$lightId").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }

        // Return to All and sort by Altitude: Alpha Lantern (z=25, delta=0m) moves above Zebra Vendor (z=45, delta=+20m).
        val _ = composeRule.onNodeWithTag("radar_object_filter_all").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("radar_object_row_$scriptedId").fetchSemanticsNode()
                val _ = composeRule.onNodeWithTag("radar_object_row_$lightId").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        val _ = composeRule.onNodeWithTag("radar_sort_chip").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_sort_option_altitude")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val lightTop = composeRule.onNodeWithTag("radar_object_row_$lightId").fetchSemanticsNode().boundsInRoot.top
                val scriptedTop = composeRule.onNodeWithTag("radar_object_row_$scriptedId").fetchSemanticsNode().boundsInRoot.top
                lightTop < scriptedTop
            }.getOrDefault(false)
        }
    }

    @Test
    fun rlvaHideNamesAndHideLocationDisableRestrictedRadarControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val targetId = UUID(0L, 7001L)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(NearbyAvatar(targetId, "Secret Name", x = 132, y = 128, z = 25, distance = 4.0)),
        )
        app.host.session.setRlvaEnabled(true)
        val _ = app.host.session.rlva.processCommand(UUID(0L, 9999L), "Lock", "@shownames=n,showloc=n")
        app.host.rlvaEnabled.value = true
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                    Box(Modifier.width(420.dp).height(900.dp)) {
                        RadarScreen(app.host)
                    }
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("radar_search_input").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("radar_filter_same_altitude").assertIsNotEnabled()

            val _ = composeRule.onNodeWithTag("radar_sort_chip").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("radar_sort_option_name").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("radar_sort_option_altitude").assertIsNotEnabled()
        } finally {
            app.host.session.rlva.clearAll()
            app.host.session.setRlvaEnabled(false)
            app.host.rlvaEnabled.value = false
        }
    }
}
