package app.linkpoint.core.net

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.createTestViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.UUID

class MultipleObjectUpdateBatchTest {

    private fun dummyHttp(): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    @Test
    fun encodesMultipleObjectDataBlocksInSinglePacket() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val updates = listOf(
            Messages.ObjectTransformUpdate(localId = 101L, position = Vec3(10f, 20f, 30f)),
            Messages.ObjectTransformUpdate(localId = 102L, position = Vec3(40f, 50f, 60f)),
            Messages.ObjectTransformUpdate(localId = 103L, position = Vec3(70f, 80f, 90f)),
        )

        val packets = Messages.multipleObjectUpdateBatch(agentId, sessionId, updates)
        assertEquals(1, packets.size)
        val packet = packets[0]
        assertEquals(Msg.MultipleObjectUpdate, packet.id)
        assertTrue(packet.reliable)
        assertTrue(packet.body.size <= Messages.MAX_MULTI_UPDATE_BODY_BYTES)

        val r = WireReader(packet.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(3, r.u8())

        for (expected in updates) {
            assertEquals(expected.localId, r.u32())
            assertEquals(0x01, r.u8())
            val payload = r.bin1()
            assertEquals(12, payload.size)
            val pr = WireReader(payload)
            val expectedPos = requireNotNull(expected.position)
            assertEquals(expectedPos.x, pr.f32(), 1e-5f)
            assertEquals(expectedPos.y, pr.f32(), 1e-5f)
            assertEquals(expectedPos.z, pr.f32(), 1e-5f)
        }
        assertEquals(0, r.remaining)
    }

    @Test
    fun chunksLargeSelectionsUnder1100ByteMtuCeiling() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        // Each position-only entry is 4 + 1 + 1 + 12 = 18 bytes.
        // 100 entries = 1800 bytes + 33 header -> must split into multiple packets <= 1100 bytes.
        val updates = (1L..100L).map { id ->
            Messages.ObjectTransformUpdate(
                localId = id,
                position = Vec3(id.toFloat(), 128f, 25f),
            )
        }

        val packets = Messages.multipleObjectUpdateBatch(agentId, sessionId, updates)
        assertTrue("Expected at least 2 packets, got ${packets.size}", packets.size >= 2)

        val decodedIds = mutableListOf<Long>()
        for (packet in packets) {
            assertEquals(Msg.MultipleObjectUpdate, packet.id)
            assertTrue(
                "Packet body ${packet.body.size} exceeded ${Messages.MAX_MULTI_UPDATE_BODY_BYTES}",
                packet.body.size <= Messages.MAX_MULTI_UPDATE_BODY_BYTES,
            )
            val r = WireReader(packet.body)
            assertEquals(agentId, r.uuid())
            assertEquals(sessionId, r.uuid())
            val count = r.u8()
            assertTrue(count in 1..255)
            repeat(count) {
                decodedIds += r.u32()
                assertEquals(0x01, r.u8())
                val payload = r.bin1()
                assertEquals(12, payload.size)
            }
            assertEquals(0, r.remaining)
        }
        assertEquals((1L..100L).toList(), decodedIds)
    }

    @Test
    fun skipsNoOpUpdatesAndReturnsEmptyForEmptyInput() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        assertTrue(Messages.multipleObjectUpdateBatch(agentId, sessionId, emptyList()).isEmpty())
        assertTrue(
            Messages.multipleObjectUpdateBatch(
                agentId,
                sessionId,
                listOf(Messages.ObjectTransformUpdate(localId = 1L)),
            ).isEmpty(),
        )
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun viewerSessionEditObjectTransformsBatchUpdatesSceneOptimistically() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val circuit = Circuit(
            scope = scope,
            remote = InetSocketAddress("127.0.0.1", 9000),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val session = createTestViewerSession(http = dummyHttp(), scope = scope)
            val stateField = ViewerSession::class.java.getDeclaredField("_state")
            stateField.isAccessible = true
            (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

            val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
            agentField.isAccessible = true
            agentField.set(session, UUID.randomUUID())

            val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
            sessionField.isAccessible = true
            sessionField.set(session, UUID.randomUUID())

            val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
            circuitField.isAccessible = true
            circuitField.set(session, circuit)

            session.scene.putForTest(
                SimObject(localId = 10L, fullId = UUID(0L, 10L), position = Vec3(10f, 10f, 20f), rotation = Quat.IDENTITY),
            )
            session.scene.putForTest(
                SimObject(localId = 20L, fullId = UUID(0L, 20L), position = Vec3(30f, 10f, 20f), rotation = Quat.IDENTITY),
            )

            session.editObjectTransformsBatch(
                listOf(
                    Messages.ObjectTransformUpdate(localId = 10L, position = Vec3(25f, 10f, 20f)),
                    Messages.ObjectTransformUpdate(localId = 20L, position = Vec3(25f, 10f, 20f)),
                ),
            )

            assertEquals(Vec3(25f, 10f, 20f), session.scene.get(10L)?.position)
            assertEquals(Vec3(25f, 10f, 20f), session.scene.get(20L)?.position)
        } finally {
            circuit.close()
            scope.cancel()
        }
    }
}
