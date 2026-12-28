package app.linkpoint.core

import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class RlvaReachQueryTest {

    private fun newSessionWithSelfAvatar(avatarPos: Vec3 = Vec3(128f, 128f, 25f)): Pair<ViewerSession, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = createTestViewerSession(
            http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL),
            scope = scope,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        val agentId = UUID(0xAAAA_0001L, 0x1L)
        session.agentIdBacking = agentId
        session.setAgentPositionForTest(avatarPos)
        session.scene.putForTest(
            SimObject(
                localId = 100L,
                fullId = agentId,
                pcode = PCode.AVATAR,
                position = avatarPos,
            ),
        )
        session.setRlvaEnabled(true)
        return session to scope
    }

    @Test
    fun `third person orbit allows nearby chair while alt-cam blocks distant chair`() {
        val (session, scope) = newSessionWithSelfAvatar(Vec3(128f, 128f, 25f))
        try {
            val controllerId = UUID(0xBBBB_0001L, 1L)
            val _ = session.rlva.processCommand(controllerId, "Collar", "@fartouch=n,sittp=n")

            val nearChairId = UUID(0xCCCC_0001L, 1L)
            val nearChair = SimObject(
                localId = 201L,
                fullId = nearChairId,
                position = Vec3(129.0f, 128f, 25f), // 1.0 m from avatar
            )
            val farChairId = UUID(0xCCCC_0002L, 2L)
            val farChair = SimObject(
                localId = 202L,
                fullId = farChairId,
                position = Vec3(138.0f, 128f, 25f), // 10.0 m from avatar
            )
            session.scene.putForTest(nearChair)
            session.scene.putForTest(farChair)

            // Nearby object (1.0 m from avatar) is allowed under 1.5 m limit regardless of camera distance.
            val nearTouch = session.queryRlvaTouchReach(nearChair.localId, nearChair.position)
            assertTrue("Nearby object must be touchable under 1.5 m limit", nearTouch.allowed)
            assertFalse(nearTouch.blockedByRlva)
            assertEquals(1.5f, nearTouch.maxDistanceMeters ?: -1f, 1e-4f)
            assertEquals(1.0f, nearTouch.avatarDistanceMeters ?: -1f, 1e-3f)

            val nearSit = session.queryRlvaSitReach(nearChairId)
            assertTrue("Nearby object must be sittable under 1.5 m limit", nearSit.allowed)
            assertFalse(nearSit.blockedByRlva)
            assertFalse(nearSit.blockedByDistance)
            assertEquals(1.5f, nearSit.maxDistanceMeters ?: -1f, 1e-4f)

            // Distant object (10.0 m from avatar) is blocked even if camera alt-cams close to it.
            val farTouch = session.queryRlvaTouchReach(farChair.localId, farChair.position)
            assertFalse("Distant object must be blocked by @fartouch", farTouch.allowed)
            assertTrue(farTouch.blockedByRlva)
            assertEquals(1.5f, farTouch.maxDistanceMeters ?: -1f, 1e-4f)
            assertEquals(10.0f, farTouch.avatarDistanceMeters ?: -1f, 1e-3f)

            val farSit = session.queryRlvaSitReach(farChairId)
            assertFalse("Distant object must be blocked by @sittp", farSit.allowed)
            assertTrue(farSit.blockedByRlva)
            assertTrue(farSit.blockedByDistance)
            assertFalse(farSit.blockedBySitRestriction)
            assertEquals(1.5f, farSit.maxDistanceMeters ?: -1f, 1e-4f)

            // Side-effect-free queries must never emit ViewerNotice.Error.
            assertTrue(
                "Side-effect-free reach queries must not emit error notices",
                session.notices.replayCache.filterIsInstance<ViewerNotice.Error>().isEmpty(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `touch reach query exempts huds and self-attached linksets but not other avatars attachments`() {
        val (session, scope) = newSessionWithSelfAvatar(Vec3(128f, 128f, 25f))
        try {
            val controllerId = UUID(0xBBBB_0002L, 1L)
            val _ = session.rlva.processCommand(controllerId, "Collar", "@fartouch=n")

            // Direct HUD prim and child prim of HUD linkset.
            val hudRoot = SimObject(
                localId = 301L,
                fullId = UUID(0xDDDD_0001L, 1L),
                parentId = 100L,
                attachmentPoint = 35, // HUD Center
                position = Vec3(0f, 0f, 0f),
            )
            val hudChild = SimObject(
                localId = 302L,
                fullId = UUID(0xDDDD_0001L, 2L),
                parentId = 301L,
                position = Vec3(0f, 0.1f, 0f),
            )
            // Self-attached worn root and child prim.
            val wornRoot = SimObject(
                localId = 303L,
                fullId = UUID(0xDDDD_0002L, 1L),
                parentId = 100L,
                attachmentPoint = 1, // Chest
                position = Vec3(0f, 0f, 0f),
            )
            val wornChild = SimObject(
                localId = 304L,
                fullId = UUID(0xDDDD_0002L, 2L),
                parentId = 303L,
                position = Vec3(0f, 0.05f, 0f),
            )
            // Another avatar 10 m away wearing an attachment.
            val otherAvatar = SimObject(
                localId = 400L,
                fullId = UUID(0xEEEE_0001L, 1L),
                pcode = PCode.AVATAR,
                position = Vec3(138f, 128f, 25f),
            )
            val otherWorn = SimObject(
                localId = 401L,
                fullId = UUID(0xEEEE_0001L, 2L),
                parentId = 400L,
                attachmentPoint = 1, // Chest
                position = Vec3(0f, 0f, 0f),
            )

            for (o in listOf(hudRoot, hudChild, wornRoot, wornChild, otherAvatar, otherWorn)) {
                session.scene.putForTest(o)
            }

            // Even with a distant synthetic worldPoint, HUD and self-attached prims are exempt.
            val distantPoint = Vec3(200f, 200f, 25f)
            for (exempt in listOf(hudRoot, hudChild, wornRoot, wornChild)) {
                val reach = session.queryRlvaTouchReach(exempt.localId, distantPoint)
                assertTrue("HUD/self-attachment ${exempt.localId} must be exempt", reach.allowed)
                assertTrue(reach.exemptAsHudOrSelfAttachment)
            }

            // Another avatar's attachment 10 m away is NOT exempt.
            val otherReach = session.queryRlvaTouchReach(otherWorn.localId, Vec3(138f, 128f, 25f))
            assertFalse("Other avatar's distant attachment must be blocked by @fartouch", otherReach.allowed)
            assertFalse(otherReach.exemptAsHudOrSelfAttachment)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `reach queries honor tolerance, rlvaEnabled bypass, and live avatar movement`() {
        val (session, scope) = newSessionWithSelfAvatar(Vec3(128f, 128f, 25f))
        try {
            val controllerId = UUID(0xBBBB_0003L, 1L)
            val _ = session.rlva.processCommand(controllerId, "Collar", "@fartouch=n,sittp=n")

            val boundaryId = UUID(0xFFFF_0001L, 1L)
            val boundaryObj = SimObject(
                localId = 501L,
                fullId = boundaryId,
                position = Vec3(129.5005f, 128f, 25f), // 1.5005 m -> within 1e-3f tolerance
            )
            val justOutsideId = UUID(0xFFFF_0002L, 2L)
            val justOutsideObj = SimObject(
                localId = 502L,
                fullId = justOutsideId,
                position = Vec3(129.502f, 128f, 25f), // 1.502 m -> outside 1e-3f tolerance
            )
            session.scene.putForTest(boundaryObj)
            session.scene.putForTest(justOutsideObj)

            assertTrue(session.queryRlvaTouchReach(boundaryObj.localId, boundaryObj.position).allowed)
            assertTrue(session.queryRlvaSitReach(boundaryId).allowed)
            assertFalse(session.queryRlvaTouchReach(justOutsideObj.localId, justOutsideObj.position).allowed)
            assertFalse(session.queryRlvaSitReach(justOutsideId).allowed)

            // Disabling RLVa bypasses immediately via parameter or session toggle.
            assertTrue(session.queryRlvaTouchReach(justOutsideObj.localId, justOutsideObj.position, rlvaEnabled = false).allowed)
            assertTrue(session.queryRlvaSitReach(justOutsideId, rlvaEnabled = false).allowed)

            // Moving the avatar closer updates reachability automatically.
            val closerPos = Vec3(129.0f, 128f, 25f)
            session.setAgentPositionForTest(closerPos)
            session.scene.putForTest(
                SimObject(
                    localId = 100L,
                    fullId = session.selfId,
                    pcode = PCode.AVATAR,
                    position = closerPos,
                ),
            )
            assertNotNull(session.agentPosition.value)
            assertTrue(session.queryRlvaTouchReach(justOutsideObj.localId, justOutsideObj.position).allowed)
            assertTrue(session.queryRlvaSitReach(justOutsideId).allowed)
        } finally {
            scope.cancel()
        }
    }
}
