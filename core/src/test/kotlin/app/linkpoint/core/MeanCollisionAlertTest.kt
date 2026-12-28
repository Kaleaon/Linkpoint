package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class MeanCollisionAlertTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun meanCollisionBody(vararg entries: Quad): ByteArray {
        val w = WireWriter().u8(entries.size)
        for (e in entries) {
            w.uuid(e.perp).u32(e.time).f32(e.mag).u8(e.type)
        }
        return w.toByteArray()
    }

    private data class Quad(val perp: UUID, val time: Long, val mag: Float, val type: Int)

    @Test
    fun wireIdAndDecoderParseAllCollisionTypesAndMalformedPayloads() {
        assertEquals((0xFFFF0000L or 136L).toInt(), Msg.MeanCollisionAlert)

        val ids = List(7) { UUID.randomUUID() }
        val body = meanCollisionBody(
            Quad(ids[0], 100L, 0.5f, 0),
            Quad(ids[1], 101L, 1.5f, 1),
            Quad(ids[2], 102L, 8.25f, 2),
            Quad(ids[3], 103L, 2.0f, 3),
            Quad(ids[4], 104L, 3.0f, 4),
            Quad(ids[5], 105L, 4.5f, 5),
            Quad(ids[6], 106L, Float.NaN, 99),
        )
        val decoded = Messages.parse(Msg.MeanCollisionAlert, body) as Incoming.MeanCollisionAlert
        assertEquals(7, decoded.collisions.size)
        assertEquals(MeanCollisionType.NONE, decoded.collisions[0].type)
        assertEquals(MeanCollisionType.BUMP, decoded.collisions[1].type)
        assertEquals(MeanCollisionType.PUSH_OBJECT, decoded.collisions[2].type)
        assertEquals(8.25f, decoded.collisions[2].magnitude, 1e-4f)
        assertEquals(MeanCollisionType.SELECTED_OBJECT, decoded.collisions[3].type)
        assertEquals(MeanCollisionType.SCRIPTED_OBJECT, decoded.collisions[4].type)
        assertEquals(MeanCollisionType.PHYSICAL_OBJECT, decoded.collisions[5].type)
        assertEquals(MeanCollisionType.UNKNOWN, decoded.collisions[6].type)
        assertEquals(99, decoded.collisions[6].rawType)
        assertEquals(0f, decoded.collisions[6].magnitude, 1e-4f)

        // Empty body must not throw.
        val empty = Messages.parse(Msg.MeanCollisionAlert, ByteArray(0)) as Incoming.MeanCollisionAlert
        assertTrue(empty.collisions.isEmpty())

        // Count > available bytes: preserves valid entries and stops cleanly without throwing.
        val truncated = WireWriter()
            .u8(3)
            .uuid(ids[1]).u32(200L).f32(5.0f).u8(1)
            .bytes(ByteArray(10)) // incomplete second entry
            .toByteArray()
        val parsedTruncated = Messages.parse(Msg.MeanCollisionAlert, truncated) as Incoming.MeanCollisionAlert
        assertEquals(1, parsedTruncated.collisions.size)
        assertEquals(ids[1], parsedTruncated.collisions[0].perpetratorId)
        assertEquals(MeanCollisionType.BUMP, parsedTruncated.collisions[0].type)
    }

    @Test
    fun viewerSessionRecordsMeanCollisionsRequestsUnknownNamesAndThrottlesDuplicates() = runBlocking {
        val fakeClock = AtomicLong(10_000L)
        val s = scope()
        FakeSim().use { sim ->
            val session = ViewerSession(
                http = noHttp,
                scope = s,
                clock = fakeClock::get,
                meanCollisionCooldownMs = 5_000L,

                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim))
                val perpA = UUID.randomUUID()
                val perpB = UUID.randomUUID()

                // 1. Inject a bump from unknown perpetrator A.
                sim.inject(Outgoing(Msg.MeanCollisionAlert, meanCollisionBody(Quad(perpA, 1700000000L, 4.2f, 1)), true))

                // Recorded in meanCollisions, UUIDNameRequest resolves "Pal Friendly" from FakeSim, and alert posted.
                val _ = session.meanCollisions.awaitStateValue(what = "resolved mean collision") { list ->
                    list.firstOrNull { it.perpetratorId == perpA && it.perpetratorName == "Pal Friendly" }
                }
                val initialAlerts = session.notifications.awaitStateValue(what = "initial simulator alert") { list ->
                    list.filter { it.kind == NotificationKind.SIMULATOR_ALERT }.takeIf { it.isNotEmpty() }
                }
                assertEquals(1, initialAlerts.size)
                assertTrue(initialAlerts[0].body.contains("bumped into you"))
                assertTrue(session.chat.value.any { it.kind == ChatKind.SYSTEM && it.text.contains("bumped into you") })

                // 2. Rapid duplicate burst (same perpA + same type=1 within cooldown) must NOT flood notifications.
                repeat(5) {
                    fakeClock.addAndGet(200L)
                    sim.inject(Outgoing(Msg.MeanCollisionAlert, meanCollisionBody(Quad(perpA, 1700000001L + it, 6.0f, 1)), true))
                }
                val _ = session.meanCollisions.awaitState(what = "6 recorded mean collisions") { it.size >= 6 }
                val alertsAfterBurst = session.notifications.value.filter { it.kind == NotificationKind.SIMULATOR_ALERT }
                assertEquals("Duplicate alerts within cooldown must be coalesced", 1, alertsAfterBurst.size)

                // 3. Different collision type (llPushObject = 2) from perpA should alert immediately.
                sim.inject(Outgoing(Msg.MeanCollisionAlert, meanCollisionBody(Quad(perpA, 1700000010L, 12.0f, 2)), true))
                val alertsAfterPush = session.notifications.awaitStateValue(what = "2nd simulator alert after push") { list ->
                    list.filter { it.kind == NotificationKind.SIMULATOR_ALERT }.takeIf { it.size >= 2 }
                }
                assertEquals(2, alertsAfterPush.size)
                assertTrue(alertsAfterPush.any { it.body.contains("llPushObject") && it.body.contains("Pal Friendly") })

                // 4. Different perpetrator (perpB) with type=1 should alert immediately.
                sim.inject(Outgoing(Msg.MeanCollisionAlert, meanCollisionBody(Quad(perpB, 1700000011L, 3.0f, 1)), true))
                val alertsAfterPerpB = session.notifications.awaitStateValue(what = "3rd simulator alert after perpB") { list ->
                    list.filter { it.kind == NotificationKind.SIMULATOR_ALERT }.takeIf { it.size >= 3 }
                }
                assertEquals(3, alertsAfterPerpB.size)

                // 5. After cooldown expires, same (perpA, type=1) alerts again.
                fakeClock.addAndGet(6_000L)
                sim.inject(Outgoing(Msg.MeanCollisionAlert, meanCollisionBody(Quad(perpA, 1700000020L, 5.0f, 1)), true))
                val alertsAfterCooldown = session.notifications.awaitStateValue(what = "4th simulator alert after cooldown") { list ->
                    list.filter { it.kind == NotificationKind.SIMULATOR_ALERT }.takeIf { it.size >= 4 }
                }
                assertEquals(4, alertsAfterCooldown.size)
            } finally {
                session.logout()
                s.cancel()
            }
        }
    }
}
