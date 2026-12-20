package app.linkpoint.core.wear

import app.linkpoint.core.tools.PresenceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WearDataLayerContractTest {
    @Test
    fun `snapshot round-trips through payload map and normalizes fields`() {
        val original = WearPresenceSnapshot(
            connected = true,
            regionName = "  Ahern  ",
            onlineFriendsCount = 12,
            unreadImCount = 3,
            voiceActive = true,
            voiceMuted = true,
            presenceStatus = PresenceStatus.BUSY,
            updatedAtMs = 1_700_000_000_000L,
        )

        val encoded = original.toPayloadMap()
        val decoded = WearPresenceSnapshot.fromPayloadMap(encoded)

        assertTrue(decoded.connected)
        assertEquals("Ahern", decoded.regionName)
        assertEquals(12, decoded.onlineFriendsCount)
        assertEquals(3, decoded.unreadImCount)
        assertTrue(decoded.voiceActive)
        assertTrue(decoded.voiceMuted)
        assertEquals(PresenceStatus.BUSY, decoded.presenceStatus)
        assertTrue(decoded.isAway)
        assertEquals(1_700_000_000_000L, decoded.updatedAtMs)
    }

    @Test
    fun `disconnected snapshot normalizes to offline defaults`() {
        val raw = WearPresenceSnapshot(
            connected = false,
            regionName = "Sandboxes",
            onlineFriendsCount = 5,
            unreadImCount = 2,
            voiceActive = true,
            voiceMuted = true,
            presenceStatus = PresenceStatus.AWAY,
            updatedAtMs = 42L,
        )

        val decoded = WearPresenceSnapshot.fromPayloadMap(raw.toPayloadMap())
        assertFalse(decoded.connected)
        assertNull(decoded.regionName)
        assertEquals(0, decoded.onlineFriendsCount)
        assertEquals(0, decoded.unreadImCount)
        assertFalse(decoded.voiceActive)
        assertFalse(decoded.voiceMuted)
        assertEquals(PresenceStatus.ONLINE, decoded.presenceStatus)
        assertFalse(decoded.isAway)
        assertEquals(42L, decoded.updatedAtMs)
    }

    @Test
    fun `wear commands encode and decode cleanly`() {
        val commands = listOf(
            WearCommand.ToggleVoiceMute,
            WearCommand.ToggleAway,
            WearCommand.SetPresence(PresenceStatus.ONLINE),
            WearCommand.SetPresence(PresenceStatus.AWAY),
            WearCommand.SetPresence(PresenceStatus.BUSY),
            WearCommand.TeleportHome,
            WearCommand.RequestSync,
        )

        for (command in commands) {
            val (path, payload) = command.toPathAndPayload()
            assertEquals(command, WearCommand.fromPathAndPayload(path, payload))
        }

        assertNull(WearCommand.fromPathAndPayload("/unknown/path", ByteArray(0)))
        assertNull(WearCommand.fromPathAndPayload(WearDataLayerPaths.CMD_SET_PRESENCE, ByteArray(0)))
    }

    @Test
    fun `interactive wear commands round-trip and reject malformed payloads`() {
        val peerUuid = "11111111-2222-3333-4444-555555555555"
        val commands = listOf(
            WearCommand.SendImReply(peerId = peerUuid, message = "On my way!", peerName = "Alice"),
            WearCommand.SendImReply(peerId = peerUuid, message = "Be right there", peerName = null),
            WearCommand.RunQuickRoutine("photo_studio"),
            WearCommand.StopQuickRoutine,
            WearCommand.CaptureSnapshot(countdownSeconds = 0),
            WearCommand.CaptureSnapshot(countdownSeconds = 3),
        )

        for (command in commands) {
            val (path, payload) = command.toPathAndPayload()
            assertEquals(command, WearCommand.fromPathAndPayload(path, payload))
        }

        // Empty payload defaults CaptureSnapshot countdown to 0.
        assertEquals(
            WearCommand.CaptureSnapshot(0),
            WearCommand.fromPathAndPayload(WearDataLayerPaths.CMD_CAPTURE_SNAPSHOT, ByteArray(0)),
        )

        // Malformed payloads must return null.
        assertNull(WearCommand.fromPathAndPayload(WearDataLayerPaths.CMD_SEND_IM_REPLY, null))
        assertNull(WearCommand.fromPathAndPayload(WearDataLayerPaths.CMD_SEND_IM_REPLY, "not-json".toByteArray()))
        assertNull(
            WearCommand.fromPathAndPayload(
                WearDataLayerPaths.CMD_SEND_IM_REPLY,
                """{"peerId":"not-a-uuid","message":"hi"}""".toByteArray(),
            ),
        )
        assertNull(
            WearCommand.fromPathAndPayload(
                WearDataLayerPaths.CMD_SEND_IM_REPLY,
                """{"peerId":"$peerUuid","message":"   "}""".toByteArray(),
            ),
        )
        assertNull(WearCommand.fromPathAndPayload(WearDataLayerPaths.CMD_RUN_QUICK_ROUTINE, "  ".toByteArray()))
        assertNull(WearCommand.fromPathAndPayload(WearDataLayerPaths.CMD_CAPTURE_SNAPSHOT, "bad".toByteArray()))
        assertNull(
            WearCommand.fromPathAndPayload(
                WearDataLayerPaths.CMD_CAPTURE_SNAPSHOT,
                """{"countdownSeconds":-1}""".toByteArray(),
            ),
        )
        assertNull(
            WearCommand.fromPathAndPayload(
                WearDataLayerPaths.CMD_CAPTURE_SNAPSHOT,
                """{"countdownSeconds":99}""".toByteArray(),
            ),
        )
    }

    @Test
    fun `unread IM snapshot enforces 5-thread cap, 120-char preview truncation, and malformed guards`() {
        val longPreview = "x".repeat(200)
        val threads = (1..8).map { i ->
            WearImPreview(
                peerId = "00000000-0000-0000-0000-00000000000$i",
                peerName = "Resident $i",
                lastMessagePreview = if (i == 8) longPreview else "Hello $i",
                unreadCount = i,
                timestampMs = i * 1_000L,
            )
        }
        val original = WearImUnreadSnapshot(connected = true, threads = threads, updatedAtMs = 99_000L)
        val decoded = WearImUnreadSnapshot.fromPayloadBytes(original.toPayloadBytes())

        assertTrue(decoded.connected)
        assertEquals(WearSyncBounds.MAX_UNREAD_IM_THREADS, decoded.threads.size)
        assertEquals("Resident 8", decoded.threads.first().peerName)
        assertEquals(WearSyncBounds.MAX_IM_PREVIEW_CHARS, decoded.threads.first().lastMessagePreview.length)
        assertEquals(99_000L, decoded.updatedAtMs)

        assertEquals(WearImUnreadSnapshot.EMPTY, WearImUnreadSnapshot.fromJsonString("not-json"))
        assertEquals(WearImUnreadSnapshot.EMPTY, WearImUnreadSnapshot.fromJsonString(null))
    }

    @Test
    fun `radar snapshot sorts by ascending distance, caps to 12 avatars, and guards malformed JSON`() {
        val avatars = (1..16).map { i ->
            WearNearbyAvatar(
                id = "av-$i",
                displayName = "Avatar $i",
                distanceMeters = if (i == 1) null else (20 - i).toDouble(),
            )
        }
        val original = WearRadarSnapshot(connected = true, avatars = avatars, totalCount = 16, updatedAtMs = 5_000L)
        val decoded = WearRadarSnapshot.fromPayloadBytes(original.toPayloadBytes())

        assertTrue(decoded.connected)
        assertEquals(WearSyncBounds.MAX_RADAR_AVATARS, decoded.avatars.size)
        assertEquals(16, decoded.totalCount)
        assertEquals("av-16", decoded.avatars.first().id)
        assertEquals(4.0, decoded.avatars.first().distanceMeters!!, 0.001)
        assertEquals(WearRadarSnapshot.EMPTY, WearRadarSnapshot.fromJsonString("{broken"))
    }

    @Test
    fun `routines snapshot caps to 8 items, preserves run status, and guards malformed JSON`() {
        val items = (1..10).map { i ->
            WearQuickRoutineItem(
                id = "routine_$i",
                name = "Routine $i",
                summary = "Step summary $i",
                iconKey = "PHOTO_CAMERA",
                stepCount = i,
                isBuiltIn = i <= 6,
            )
        }
        val original = WearRoutinesSnapshot(
            connected = true,
            routines = items,
            runState = WearRoutineRunState.RUNNING,
            activeRoutineId = "routine_1",
            activeRoutineName = "Routine 1",
            stepIndex = 2,
            totalSteps = 4,
            statusMessage = "Portrait Look",
            updatedAtMs = 77_000L,
        )
        val decoded = WearRoutinesSnapshot.fromPayloadBytes(original.toPayloadBytes())

        assertTrue(decoded.connected)
        assertEquals(WearSyncBounds.MAX_QUICK_ROUTINES, decoded.routines.size)
        assertEquals(WearRoutineRunState.RUNNING, decoded.runState)
        assertEquals("routine_1", decoded.activeRoutineId)
        assertEquals(2, decoded.stepIndex)
        assertEquals(4, decoded.totalSteps)
        assertEquals("Portrait Look", decoded.statusMessage)
        assertEquals(WearRoutinesSnapshot.EMPTY, WearRoutinesSnapshot.fromJsonString("[]"))
    }

    @Test
    fun `camera status snapshot round-trips and guards malformed JSON`() {
        val saved = WearCameraStatusSnapshot(
            state = WearCameraCaptureState.SAVED,
            fileName = "Linkpoint_20261219.jpg",
            updatedAtMs = 12_345L,
        )
        assertEquals(saved, WearCameraStatusSnapshot.fromPayloadBytes(saved.toPayloadBytes()))

        val err = WearCameraStatusSnapshot(
            state = WearCameraCaptureState.ERROR,
            errorMessage = "Open the 3D view on your phone to capture a snapshot",
            updatedAtMs = 12_346L,
        )
        assertEquals(err, WearCameraStatusSnapshot.fromPayloadBytes(err.toPayloadBytes()))
        assertEquals(WearCameraStatusSnapshot.IDLE, WearCameraStatusSnapshot.fromJsonString("invalid"))
    }

    @Test
    fun `snapshot round-trips KEY_APP_LANGUAGE_TAG and trims whitespace`() {
        val original = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 3,
            updatedAtMs = 99_000L,
            appLanguageTag = "  ja  ",
        )

        val payload = original.toPayloadMap()
        assertEquals("ja", payload[WearPresenceKeys.KEY_APP_LANGUAGE_TAG])

        val decoded = WearPresenceSnapshot.fromPayloadMap(payload)
        assertEquals("ja", decoded.appLanguageTag)
        assertTrue(decoded.connected)
        assertEquals("Ahern", decoded.regionName)
    }

    @Test
    fun `offline snapshot preserves KEY_APP_LANGUAGE_TAG and blank tag clears override`() {
        val offlineLocalized = WearPresenceSnapshot(
            connected = false,
            regionName = "ShouldBeCleared",
            onlineFriendsCount = 5,
            updatedAtMs = 55L,
            appLanguageTag = "  pt-BR  ",
        )

        val payload = offlineLocalized.toPayloadMap()
        assertEquals("pt-BR", payload[WearPresenceKeys.KEY_APP_LANGUAGE_TAG])

        val decoded = WearPresenceSnapshot.fromPayloadMap(payload)
        assertFalse(decoded.connected)
        assertNull(decoded.regionName)
        assertEquals(0, decoded.onlineFriendsCount)
        assertEquals(55L, decoded.updatedAtMs)
        assertEquals("pt-BR", decoded.appLanguageTag)

        val systemDefault = WearPresenceSnapshot(connected = false, appLanguageTag = "   ")
        val clearedPayload = systemDefault.toPayloadMap()
        assertEquals("", clearedPayload[WearPresenceKeys.KEY_APP_LANGUAGE_TAG])
        assertEquals("", WearPresenceSnapshot.fromPayloadMap(clearedPayload).appLanguageTag)
    }

    @Test
    fun `legacy payload omitting KEY_APP_LANGUAGE_TAG decodes cleanly to empty string`() {
        val legacyPayload = mapOf<String, Any?>(
            WearPresenceKeys.CONNECTED to true,
            WearPresenceKeys.REGION_NAME to "Morris",
            WearPresenceKeys.ONLINE_FRIENDS_COUNT to 2,
            WearPresenceKeys.UNREAD_IM_COUNT to 1,
            WearPresenceKeys.VOICE_ACTIVE to false,
            WearPresenceKeys.VOICE_MUTED to false,
            WearPresenceKeys.PRESENCE_STATUS to PresenceStatus.ONLINE.name,
            WearPresenceKeys.UPDATED_AT_MS to 10L,
        )

        val decoded = WearPresenceSnapshot.fromPayloadMap(legacyPayload)
        assertTrue(decoded.connected)
        assertEquals("Morris", decoded.regionName)
        assertEquals("", decoded.appLanguageTag)
    }
}
