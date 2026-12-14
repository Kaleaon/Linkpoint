package app.linkpoint.viewer.ui

import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.TrackedFriendLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class FriendMapTrackingUiTest {

    @Test
    fun canLocateFriendOnMapRequiresOnlineAndReciprocalMapRight() {
        val selfId = UUID.randomUUID()
        val friendId = UUID.randomUUID()

        val onlineWithMap = Friend(
            id = friendId,
            name = "Ada Resident",
            online = true,
            rightsGiven = FriendRights.ONLINE,
            rightsHas = FriendRights.ONLINE or FriendRights.MAP,
        )
        assertTrue(canLocateFriendOnMap(onlineWithMap, selfId))

        // Online without reciprocal MAP right (even if we granted them MAP)
        val onlineWithoutMap = onlineWithMap.copy(
            rightsGiven = FriendRights.ONLINE or FriendRights.MAP,
            rightsHas = FriendRights.ONLINE,
        )
        assertFalse(canLocateFriendOnMap(onlineWithoutMap, selfId))

        // Offline with MAP right
        val offlineWithMap = onlineWithMap.copy(online = false)
        assertFalse(canLocateFriendOnMap(offlineWithMap, selfId))

        // Unknown online status with MAP right
        val unknownStatus = onlineWithMap.copy(online = null)
        assertFalse(canLocateFriendOnMap(unknownStatus, selfId))

        // Cannot locate self
        assertFalse(canLocateFriendOnMap(onlineWithMap.copy(id = selfId), selfId))
    }

    @Test
    fun centerViewportOnTrackedFriendCentersWhenLocatedAndIgnoresUnavailable() {
        val start = WorldMapViewport(centerGridX = 1000.5f, centerGridY = 1000.5f, tileSizePx = 128f)
        val friendId = UUID.randomUUID()

        val located = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = 1005.0 * 256.0 + 128.0,
            globalY = 1010.0 * 256.0 + 64.0,
        )
        val centered = MapScreenAccessibility.centerViewportOnTrackedFriend(start, located)
        assertEquals(1005.5f, centered.centerGridX, 0.001f)
        assertEquals(1010.25f, centered.centerGridY, 0.001f)
        assertEquals(start.tileSizePx, centered.tileSizePx, 0.001f)

        // Zero-coordinate offline reply must NOT move the viewport to grid origin (0, 0)
        val unavailable = TrackedFriendLocation.fromFindAgentReply(
            friendId = friendId,
            friendName = "Ada Resident",
            globalX = 0.0,
            globalY = 0.0,
        )
        assertEquals(start, MapScreenAccessibility.centerViewportOnTrackedFriend(start, unavailable))

        // Searching state must also preserve current viewport
        val searching = TrackedFriendLocation(
            friendId = friendId,
            friendName = "Ada Resident",
            status = TrackedFriendLocation.Status.SEARCHING,
        )
        assertEquals(start, MapScreenAccessibility.centerViewportOnTrackedFriend(start, searching))
        assertEquals(start, MapScreenAccessibility.centerViewportOnTrackedFriend(start, null))
    }
}
