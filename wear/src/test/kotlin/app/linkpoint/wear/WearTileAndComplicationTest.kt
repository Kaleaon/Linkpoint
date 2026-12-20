package app.linkpoint.wear

import android.content.Context
import androidx.core.text.BidiFormatter
import androidx.test.core.app.ApplicationProvider
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCameraCaptureState
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearImPreview
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearNearbyAvatar
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.core.wear.WearQuickRoutineItem
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutineRunState
import app.linkpoint.core.wear.WearRoutinesSnapshot
import app.linkpoint.wear.complication.buildLinkpointComplicationData
import app.linkpoint.wear.data.WearCommandResult
import app.linkpoint.wear.data.WearCommandSender
import app.linkpoint.wear.data.WearPresenceDataMapCodec
import app.linkpoint.wear.data.WearPresenceStore
import app.linkpoint.wear.tile.ACTION_CAPTURE_SNAPSHOT
import app.linkpoint.wear.tile.ACTION_OPEN_COMPANION
import app.linkpoint.wear.tile.ACTION_REQUEST_SYNC
import app.linkpoint.wear.tile.ACTION_TOGGLE_AWAY
import app.linkpoint.wear.tile.ACTION_TOGGLE_VOICE_MUTE
import app.linkpoint.wear.tile.buildLinkpointTileLayout
import app.linkpoint.wear.tile.handleLinkpointTileRequest
import app.linkpoint.wear.tile.mapWearTileModel
import app.linkpoint.wear.tile.resolveTileCommand
import app.linkpoint.wear.ui.isolateWearDynamicName
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import androidx.wear.protolayout.material.Text as MaterialText

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WearTileAndComplicationTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WearPresenceStore.resetForTesting()
        WearCommandSender.resetForTesting()
    }

    @After
    fun tearDown() {
        WearPresenceStore.resetForTesting()
        WearCommandSender.resetForTesting()
    }

    @Test
    fun `wear DataMap codec round-trips presence snapshot`() {
        val snapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 8,
            unreadImCount = 2,
            voiceActive = true,
            voiceMuted = true,
            presenceStatus = PresenceStatus.AWAY,
            updatedAtMs = 123_456L,
        )

        val decoded = WearPresenceDataMapCodec.fromDataMap(WearPresenceDataMapCodec.toDataMap(snapshot))
        assertEquals(snapshot, decoded)
    }

    @Test
    fun `store persists snapshot and dispatches tile and complication refreshes on change`() {
        var tileRefreshes = 0
        var complicationRefreshes = 0
        WearPresenceStore.tileUpdateDispatcher = { tileRefreshes++ }
        WearPresenceStore.complicationUpdateDispatcher = { complicationRefreshes++ }

        val connected = WearPresenceSnapshot(
            connected = true,
            regionName = "Morris",
            onlineFriendsCount = 4,
            unreadImCount = 1,
        )
        WearPresenceStore.update(context, connected)
        assertEquals(1, tileRefreshes)
        assertEquals(1, complicationRefreshes)
        assertEquals(connected, WearPresenceStore.read(context))

        // Duplicate update does not trigger redundant refreshes.
        WearPresenceStore.update(context, connected)
        assertEquals(1, tileRefreshes)
        assertEquals(1, complicationRefreshes)
    }

    @Test
    fun `cold-process offline update hydrates persisted connected state and dispatches refreshes`() {
        // Persist a connected snapshot before simulated process death.
        val connected = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 5,
            unreadImCount = 2,
        )
        WearPresenceStore.tileUpdateDispatcher = {}
        WearPresenceStore.complicationUpdateDispatcher = {}
        WearPresenceStore.update(context, connected)

        // Simulate cold process restart (in-memory state reset, SharedPreferences retained).
        WearPresenceStore.resetForTesting()
        var tileRefreshes = 0
        var complicationRefreshes = 0
        WearPresenceStore.tileUpdateDispatcher = { tileRefreshes++ }
        WearPresenceStore.complicationUpdateDispatcher = { complicationRefreshes++ }

        // Incoming DataEvent.TYPE_DELETED -> WearPresenceSnapshot.OFFLINE must hydrate before diffing
        // and still refresh Tile and Complication to clear stale connected state.
        WearPresenceStore.update(context, WearPresenceSnapshot.OFFLINE)
        assertEquals(1, tileRefreshes)
        assertEquals(1, complicationRefreshes)
        assertEquals(WearPresenceSnapshot.OFFLINE, WearPresenceStore.read(context))

        // Subsequent duplicate OFFLINE update should not trigger redundant refreshes.
        WearPresenceStore.update(context, WearPresenceSnapshot.OFFLINE)
        assertEquals(1, tileRefreshes)
        assertEquals(1, complicationRefreshes)
    }

    @Test
    fun `tile model and layout build cleanly for connected, disconnected, and muted states on round and square viewports`() {
        val roundParams = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()
        val squareParams = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(210)
            .setScreenHeightDp(210)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_RECT)
            .build()

        val states = listOf(
            WearPresenceSnapshot.OFFLINE,
            WearPresenceSnapshot(
                connected = true,
                regionName = "Ahern",
                onlineFriendsCount = 6,
                unreadImCount = 0,
                voiceActive = true,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
            WearPresenceSnapshot(
                connected = true,
                regionName = "Sandboxes",
                onlineFriendsCount = 2,
                unreadImCount = 3,
                voiceActive = true,
                voiceMuted = true,
                presenceStatus = PresenceStatus.AWAY,
            ),
        )

        for (snapshot in states) {
            val model = mapWearTileModel(snapshot)
            assertNotNull(buildLinkpointTileLayout(context, model, roundParams))
            assertNotNull(buildLinkpointTileLayout(context, model, squareParams))
        }

        val mutedModel = mapWearTileModel(states[2])
        assertTrue(mutedModel.connected)
        assertTrue(mutedModel.voiceMuted)
        assertTrue(mutedModel.isAway)
        assertEquals(R.string.wear_voice_muted, mutedModel.voiceActionLabelRes)
        assertEquals(R.string.wear_action_online, mutedModel.awayActionLabelRes)

        assertEquals(WearCommand.ToggleVoiceMute, resolveTileCommand(ACTION_TOGGLE_VOICE_MUTE))
        assertEquals(WearCommand.ToggleAway, resolveTileCommand(ACTION_TOGGLE_AWAY))
        assertEquals(WearCommand.RequestSync, resolveTileCommand(ACTION_REQUEST_SYNC))
        assertNull(resolveTileCommand("unknown"))
    }

    @Test
    fun `complication exposes unread IMs, online friends, and offline fallback across supported types`() {
        val now = Instant.ofEpochSecond(1_700_000_000L)

        // Disconnected -> offline fallback
        val offlineShort = buildLinkpointComplicationData(
            context,
            ComplicationType.SHORT_TEXT,
            WearPresenceSnapshot.OFFLINE,
        ) as ShortTextComplicationData
        assertEquals("Off", offlineShort.text.getTextAt(context.resources, now).toString())

        // Connected with 0 unread IMs -> online friends count
        val friendsSnapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 7,
            unreadImCount = 0,
        )
        val friendsShort = buildLinkpointComplicationData(
            context,
            ComplicationType.SHORT_TEXT,
            friendsSnapshot,
        ) as ShortTextComplicationData
        assertEquals("7", friendsShort.text.getTextAt(context.resources, now).toString())

        val friendsLong = buildLinkpointComplicationData(
            context,
            ComplicationType.LONG_TEXT,
            friendsSnapshot,
        ) as LongTextComplicationData
        assertEquals("7 friends online", friendsLong.text.getTextAt(context.resources, now).toString())

        // Connected with unread IMs -> unread IM count takes priority
        val unreadSnapshot = friendsSnapshot.copy(unreadImCount = 4)
        val unreadShort = buildLinkpointComplicationData(
            context,
            ComplicationType.SHORT_TEXT,
            unreadSnapshot,
        ) as ShortTextComplicationData
        assertEquals("4 IM", unreadShort.text.getTextAt(context.resources, now).toString())

        val unreadRanged = buildLinkpointComplicationData(
            context,
            ComplicationType.RANGED_VALUE,
            unreadSnapshot,
        ) as RangedValueComplicationData
        assertEquals(4f, unreadRanged.value, 0.01f)

        // Unsupported complication type returns null cleanly
        assertNull(buildLinkpointComplicationData(context, ComplicationType.PHOTO_IMAGE, unreadSnapshot))
        assertFalse(WearPresenceSnapshot.OFFLINE.connected)
    }

    @Test
    fun `disabled voice tile chip omits ACTION_TOGGLE_VOICE_MUTE while active voice chip binds it`() {
        val roundParams = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()

        val inactiveVoiceSnapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
            voiceActive = false,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        val inactiveLayout = buildLinkpointTileLayout(context, mapWearTileModel(inactiveVoiceSnapshot), roundParams)
        val inactiveClickables = collectClickableIds(inactiveLayout)
        assertFalse(
            "Disabled voice chip must not bind ACTION_TOGGLE_VOICE_MUTE, got $inactiveClickables",
            ACTION_TOGGLE_VOICE_MUTE in inactiveClickables,
        )
        assertTrue(
            "Away chip must remain clickable when voice is inactive, got $inactiveClickables",
            ACTION_TOGGLE_AWAY in inactiveClickables,
        )

        val activeVoiceSnapshot = inactiveVoiceSnapshot.copy(voiceActive = true, voiceMuted = false)
        val activeLayout = buildLinkpointTileLayout(context, mapWearTileModel(activeVoiceSnapshot), roundParams)
        val activeClickables = collectClickableIds(activeLayout)
        assertTrue(
            "Active voice chip must bind ACTION_TOGGLE_VOICE_MUTE, got $activeClickables",
            ACTION_TOGGLE_VOICE_MUTE in activeClickables,
        )
        assertTrue(ACTION_TOGGLE_AWAY in activeClickables)
    }

    @Test
    fun `onTileRequest surfaces failure and sent feedback for tile command taps`() {
        WearPresenceStore.tileUpdateDispatcher = {}
        WearPresenceStore.complicationUpdateDispatcher = {}
        WearPresenceStore.update(
            context,
            WearPresenceSnapshot(
                connected = true,
                regionName = "Ahern",
                onlineFriendsCount = 4,
                voiceActive = true,
                voiceMuted = false,
                presenceStatus = PresenceStatus.ONLINE,
            ),
        )

        val deviceConfig = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()

        WearCommandSender.dispatcher = { _, _, onResult ->
            onResult(WearCommandResult.NoConnectedPhone)
        }
        val noPhoneTile = handleLinkpointTileRequest(context, ACTION_TOGGLE_AWAY, deviceConfig)
            .get(5, TimeUnit.SECONDS)
        val noPhoneTexts = collectTexts(noPhoneTile.tileTimeline!!.timelineEntries.first().layout!!.root!!)
        assertTrue(
            "Expected 'No phone connected' in tile texts, got $noPhoneTexts",
            noPhoneTexts.contains("No phone connected"),
        )

        WearCommandSender.dispatcher = { _, _, onResult ->
            onResult(WearCommandResult.Failed("Timeout"))
        }
        val failedTile = handleLinkpointTileRequest(context, ACTION_TOGGLE_AWAY, deviceConfig)
            .get(5, TimeUnit.SECONDS)
        val failedTexts = collectTexts(failedTile.tileTimeline!!.timelineEntries.first().layout!!.root!!)
        assertTrue(
            "Expected 'Command failed' in tile texts, got $failedTexts",
            failedTexts.contains("Command failed"),
        )

        WearCommandSender.dispatcher = { _, _, onResult ->
            onResult(WearCommandResult.Sent)
        }
        val sentTile = handleLinkpointTileRequest(context, ACTION_TOGGLE_AWAY, deviceConfig)
            .get(5, TimeUnit.SECONDS)
        val sentTexts = collectTexts(sentTile.tileTimeline!!.timelineEntries.first().layout!!.root!!)
        assertTrue(
            "Expected 'Sent to phone' in tile texts, got $sentTexts",
            sentTexts.contains("Sent to phone"),
        )
    }

    @Test
    fun `wear DataMap codec and store persist multi-path companion snapshots`() {
        val imSnapshot = WearImUnreadSnapshot(
            connected = true,
            threads = listOf(
                WearImPreview(
                    peerId = "peer-1",
                    peerName = "Alice",
                    lastMessagePreview = "Hi from SL!",
                    unreadCount = 2,
                    timestampMs = 1_000L,
                ),
            ),
            updatedAtMs = 2_000L,
        )
        val radarSnapshot = WearRadarSnapshot(
            connected = true,
            avatars = listOf(
                WearNearbyAvatar(id = "a1", displayName = "Alice", distanceMeters = 5.5),
            ),
            totalCount = 1,
            updatedAtMs = 3_000L,
        )
        val routinesSnapshot = WearRoutinesSnapshot(
            connected = true,
            routines = listOf(
                WearQuickRoutineItem(id = "r1", name = "Arrive Home", summary = "2 steps"),
            ),
            runState = WearRoutineRunState.RUNNING,
            activeRoutineId = "r1",
            activeRoutineName = "Arrive Home",
            stepIndex = 1,
            totalSteps = 2,
            statusMessage = "Running",
            updatedAtMs = 4_000L,
        )
        val cameraSnapshot = WearCameraStatusSnapshot(
            state = WearCameraCaptureState.SAVED,
            fileName = "Linkpoint_01.jpg",
            updatedAtMs = 5_000L,
        )

        assertEquals(imSnapshot, WearPresenceDataMapCodec.unreadImsFromDataMap(WearPresenceDataMapCodec.toDataMap(imSnapshot)))
        assertEquals(radarSnapshot, WearPresenceDataMapCodec.radarFromDataMap(WearPresenceDataMapCodec.toDataMap(radarSnapshot)))
        assertEquals(routinesSnapshot, WearPresenceDataMapCodec.routinesFromDataMap(WearPresenceDataMapCodec.toDataMap(routinesSnapshot)))
        assertEquals(cameraSnapshot, WearPresenceDataMapCodec.cameraStatusFromDataMap(WearPresenceDataMapCodec.toDataMap(cameraSnapshot)))

        WearPresenceStore.updateUnreadIms(context, imSnapshot)
        WearPresenceStore.updateNearbyRadar(context, radarSnapshot)
        WearPresenceStore.updateRoutines(context, routinesSnapshot)
        WearPresenceStore.updateCameraStatus(context, cameraSnapshot)

        // Simulate cold process restart and verify hydration from SharedPreferences.
        WearPresenceStore.resetForTesting()
        val _ = WearPresenceStore.read(context)
        assertEquals(imSnapshot, WearPresenceStore.unreadIms.value)
        assertEquals(radarSnapshot, WearPresenceStore.nearbyRadar.value)
        assertEquals(routinesSnapshot, WearPresenceStore.routines.value)
        assertEquals(cameraSnapshot, WearPresenceStore.cameraStatus.value)
    }

    @Test
    fun `connected tile exposes shutter action and open-companion launch action`() {
        val roundParams = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()

        val connected = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 4,
            voiceActive = true,
            voiceMuted = false,
            presenceStatus = PresenceStatus.ONLINE,
        )
        val layout = buildLinkpointTileLayout(context, mapWearTileModel(connected), roundParams)
        val clickables = collectClickableIds(layout)
        assertTrue(ACTION_CAPTURE_SNAPSHOT in clickables)
        assertTrue(ACTION_OPEN_COMPANION in clickables)
        assertEquals(WearCommand.CaptureSnapshot(countdownSeconds = 0), resolveTileCommand(ACTION_CAPTURE_SNAPSHOT))

        val dispatched = mutableListOf<WearCommand>()
        WearCommandSender.dispatcher = { _, command, onResult ->
            dispatched += command
            onResult(WearCommandResult.Sent)
        }
        val tile = handleLinkpointTileRequest(context, ACTION_CAPTURE_SNAPSHOT, roundParams)
            .get(5, TimeUnit.SECONDS)
        assertNotNull(tile)
        assertEquals(listOf<WearCommand>(WearCommand.CaptureSnapshot(countdownSeconds = 0)), dispatched)
    }

    @Test
    fun `tile and complication isolate dynamic region and avatar names with BidiFormatter in Arabic while preserving LTR`() {
        val enUs = Locale.US
        val ar = Locale.forLanguageTag("ar")

        // LTR English leaves Latin region and avatar names untouched
        assertEquals("Ahern", isolateWearDynamicName("Ahern", enUs))
        assertEquals("Alice Resident", isolateWearDynamicName("Alice Resident", enUs))
        assertEquals("", isolateWearDynamicName("", ar))

        // Arabic RTL wraps Latin/mixed-script names with BidiFormatter directional isolation
        val expectedRegionAr = BidiFormatter.getInstance(ar).unicodeWrap("Ahern")
        val expectedAvatarAr = BidiFormatter.getInstance(ar).unicodeWrap("Alice Resident")
        assertEquals(expectedRegionAr, isolateWearDynamicName("Ahern", ar))
        assertEquals(expectedAvatarAr, isolateWearDynamicName("Alice Resident", ar))
        assertTrue(
            "Expected BidiFormatter to wrap Latin region name in Arabic RTL, got '$expectedRegionAr'",
            expectedRegionAr != "Ahern" && expectedRegionAr.contains("Ahern"),
        )

        val roundParams = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .setScreenDensity(2.0f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()
        val snapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 4,
            unreadImCount = 1,
        )
        val now = Instant.ofEpochSecond(1_700_000_000L)

        val previous = Locale.getDefault()
        try {
            Locale.setDefault(enUs)
            val enTileTexts = collectTexts(buildLinkpointTileLayout(context, mapWearTileModel(snapshot), roundParams))
            assertTrue("Expected plain 'Ahern' in English tile, got $enTileTexts", enTileTexts.contains("Ahern"))
            val enLong = buildLinkpointComplicationData(
                context,
                ComplicationType.LONG_TEXT,
                snapshot,
            ) as LongTextComplicationData
            assertEquals("Ahern", enLong.title!!.getTextAt(context.resources, now).toString())

            Locale.setDefault(ar)
            val arTileTexts = collectTexts(buildLinkpointTileLayout(context, mapWearTileModel(snapshot), roundParams))
            assertTrue(
                "Expected BidiFormatter-isolated '$expectedRegionAr' in Arabic tile, got $arTileTexts",
                arTileTexts.contains(expectedRegionAr),
            )
            val arLong = buildLinkpointComplicationData(
                context,
                ComplicationType.LONG_TEXT,
                snapshot,
            ) as LongTextComplicationData
            assertEquals(expectedRegionAr, arLong.title!!.getTextAt(context.resources, now).toString())
        } finally {
            Locale.setDefault(previous)
        }
    }

    private fun collectClickableIds(root: LayoutElementBuilders.LayoutElement): Set<String> {
        val ids = linkedSetOf<String>()
        walkLayout(root) { element ->
            val id = when (element) {
                is CompactChip -> element.clickable.id
                is LayoutElementBuilders.Box -> element.modifiers?.clickable?.id
                is LayoutElementBuilders.Column -> element.modifiers?.clickable?.id
                is LayoutElementBuilders.Row -> element.modifiers?.clickable?.id
                is LayoutElementBuilders.Text -> element.modifiers?.clickable?.id
                else -> null
            }
            if (!id.isNullOrEmpty()) {
                ids += id
            }
        }
        return ids
    }

    private fun collectTexts(root: LayoutElementBuilders.LayoutElement): List<String> {
        val texts = mutableListOf<String>()
        walkLayout(root) { element ->
            when (element) {
                is MaterialText -> texts.add(element.text.value)
                is LayoutElementBuilders.Text -> element.text?.value?.let { texts.add(it) }
            }
        }
        return texts
    }

    private fun walkLayout(
        element: LayoutElementBuilders.LayoutElement,
        visitor: (LayoutElementBuilders.LayoutElement) -> Unit,
    ) {
        visitor(element)
        val children: List<LayoutElementBuilders.LayoutElement> = when (element) {
            is PrimaryLayout -> listOfNotNull(element.content, element.primaryChipContent)
            is LayoutElementBuilders.Box -> element.contents
            is LayoutElementBuilders.Column -> element.contents
            is LayoutElementBuilders.Row -> element.contents
            else -> emptyList()
        }
        for (child in children) {
            walkLayout(child, visitor)
        }
    }
}
