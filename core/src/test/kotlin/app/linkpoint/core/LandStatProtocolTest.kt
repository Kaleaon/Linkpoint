package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.LandStatEntry
import app.linkpoint.core.model.LandStatReportType
import app.linkpoint.core.model.LandStatRequestFlags
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Packet
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class LandStatProtocolTest {

    private val agentId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val sessionId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val taskA = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val taskB = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val taskC = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")

    @Test
    fun landStatRequestEncodesTopScriptsAndTopCollidersFields() {
        val scriptsMsg = Messages.landStatRequest(
            agentId = agentId,
            sessionId = sessionId,
            reportType = LandStatReportType.TOP_SCRIPTS,
            requestFlags = LandStatRequestFlags.FILTER_BY_OBJECT,
            filter = "Dance Floor",
            parcelLocalId = 42,
        )
        assertEquals(Msg.LandStatRequest, scriptsMsg.id)
        val r1 = WireReader(scriptsMsg.body)
        assertEquals(agentId, r1.uuid())
        assertEquals(sessionId, r1.uuid())
        assertEquals(0L, r1.u32())
        assertEquals(LandStatRequestFlags.FILTER_BY_OBJECT, r1.u32())
        assertEquals("Dance Floor", r1.str1())
        assertEquals(42, r1.s32())
        assertEquals(0, r1.remaining)

        val collidersMsg = Messages.landStatRequest(
            agentId = agentId,
            sessionId = sessionId,
            reportType = LandStatReportType.TOP_COLLIDERS,
            requestFlags = LandStatRequestFlags.NONE,
            filter = "",
            parcelLocalId = 0,
        )
        assertEquals(Msg.LandStatRequest, collidersMsg.id)
        val r2 = WireReader(collidersMsg.body)
        assertEquals(agentId, r2.uuid())
        assertEquals(sessionId, r2.uuid())
        assertEquals(1L, r2.u32())
        assertEquals(0L, r2.u32())
        assertEquals("", r2.str1())
        assertEquals(0, r2.s32())
        assertEquals(0, r2.remaining)
    }

    @Test
    fun landStatReplyDecodesSinglePacketWithoutExtendedBlock() {
        val body = buildLandStatReplyBody(
            reportType = LandStatReportType.TOP_SCRIPTS,
            requestFlags = LandStatRequestFlags.NONE,
            totalObjectCount = 1,
            entries = listOf(
                LandStatEntry(
                    taskLocalId = 1001L,
                    taskId = taskA,
                    locationX = 128.5f,
                    locationY = 94.25f,
                    locationZ = 24.0f,
                    score = 0.842f,
                    taskName = "Dance Floor Controller",
                    ownerName = "Maya Chen",
                ),
            ),
            includeExtended = false,
        )
        val decoded = Messages.parse(Msg.LandStatReply, body)
        assertTrue(decoded is Incoming.LandStatReply)
        val reply = decoded as Incoming.LandStatReply
        assertEquals(LandStatReportType.TOP_SCRIPTS, reply.reportType)
        assertEquals(0L, reply.requestFlags)
        assertEquals(1, reply.totalObjectCount)
        assertEquals(1, reply.entries.size)
        val entry = reply.entries.single()
        assertEquals(1001L, entry.taskLocalId)
        assertEquals(taskA, entry.taskId)
        assertEquals(128.5f, entry.locationX, 0.001f)
        assertEquals(94.25f, entry.locationY, 0.001f)
        assertEquals(24.0f, entry.locationZ, 0.001f)
        assertEquals(0.842f, entry.score, 0.0001f)
        assertEquals("Dance Floor Controller", entry.taskName)
        assertEquals("Maya Chen", entry.ownerName)
        assertNull(entry.timeStamp)
        assertNull(entry.monoScore)
        assertNull(entry.publicUrls)
    }

    @Test
    fun landStatReplyDecodesExtendedBlockAndEmptyResponse() {
        val extBody = buildLandStatReplyBody(
            reportType = LandStatReportType.TOP_COLLIDERS,
            requestFlags = LandStatRequestFlags.FILTER_BY_PARCEL,
            totalObjectCount = 2,
            entries = listOf(
                LandStatEntry(
                    taskLocalId = 2001L,
                    taskId = taskA,
                    locationX = 64f,
                    locationY = 182f,
                    locationZ = 22f,
                    score = 0.519f,
                    taskName = "Vendor Terminal v4",
                    ownerName = "Liam Voss",
                    timeStamp = 1700000000f,
                    monoScore = 64.0f,
                    publicUrls = 2,
                ),
            ),
            includeExtended = true,
        )
        val extReply = Messages.parse(Msg.LandStatReply, extBody) as Incoming.LandStatReply
        assertEquals(LandStatReportType.TOP_COLLIDERS, extReply.reportType)
        assertEquals(2, extReply.totalObjectCount)
        val extEntry = extReply.entries.single()
        assertEquals(1700000000f, extEntry.timeStamp!!, 1f)
        assertEquals(64.0f, extEntry.monoScore!!, 0.01f)
        assertEquals(2, extEntry.publicUrls)

        val emptyBody = buildLandStatReplyBody(
            reportType = LandStatReportType.TOP_SCRIPTS,
            requestFlags = LandStatRequestFlags.NONE,
            totalObjectCount = 0,
            entries = emptyList(),
            includeExtended = false,
        )
        val emptyReply = Messages.parse(Msg.LandStatReply, emptyBody) as Incoming.LandStatReply
        assertEquals(0, emptyReply.totalObjectCount)
        assertTrue(emptyReply.entries.isEmpty())
    }

    @Test
    fun parcelReturnObjectsEncodesTaskIdsWhenSupplied() {
        val msg = Messages.parcelReturnObjects(
            agentId = agentId,
            sessionId = sessionId,
            localId = 15,
            returnType = 16L,
            ownerIds = emptyList(),
            taskIds = listOf(taskA, taskB),
        )
        assertEquals(Msg.ParcelReturnObjects, msg.id)
        val r = WireReader(msg.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(15, r.s32())
        assertEquals(16L, r.u32())
        assertEquals(0, r.u8()) // OwnerIDs
        assertEquals(2, r.u8()) // TaskIDs
        assertEquals(taskA, r.uuid())
        assertEquals(taskB, r.uuid())
        assertEquals(0, r.remaining)
    }

    @Test
    fun viewerSessionAccumulatesMultiPacketLandStatRepliesReturnsTasksAndResetsOnDisconnect() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val received = MutableSharedFlow<Packet>(replay = 64, extraBufferCapacity = 64)
        MockGrid().start().use { grid ->
            grid.onUdpPacket = { pkt -> val _ = received.tryEmit(pkt) }
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val result = LoginClient.login(http, LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Test User", "pw", deviceId = "t"))
            val session = createTestViewerSession(
                http = http,
                scope = scope,
            )
            try {
                session.connect(result)
                val _ = session.state.awaitFirst(what = "connected state") { it == ConnectionState.CONNECTED }

                session.requestLandStat(LandStatReportType.TOP_SCRIPTS)
                val reqPkt = received.awaitFirst(what = "LandStatRequest packet") { it.messageId == Msg.LandStatRequest }
                val reqReader = WireReader(reqPkt.body)
                val _ = reqReader.uuid() // AgentID
                val _ = reqReader.uuid() // SessionID
                assertEquals(0L, reqReader.u32())

                assertTrue(session.landStatReport.value.isLoading)

                // Send multi-packet LandStatReply (2 packets totaling 3 objects)
                val batch1 = buildLandStatReplyBody(
                    reportType = LandStatReportType.TOP_SCRIPTS,
                    requestFlags = 0L,
                    totalObjectCount = 3,
                    entries = listOf(
                        LandStatEntry(101L, taskA, 128f, 94f, 24f, 0.842f, "Dance Floor Controller", "Maya Chen"),
                        LandStatEntry(102L, taskB, 64f, 182f, 22f, 0.519f, "Vendor Terminal v4", "Liam Voss"),
                    ),
                    includeExtended = true,
                )
                grid.sendPacket(Msg.LandStatReply, batch1)
                val midState = session.landStatReport.awaitFirst(what = "first LandStat batch") {
                    it.entries.size == 2
                }
                assertTrue(midState.isLoading)
                assertEquals(3, midState.totalObjectCount)

                val batch2 = buildLandStatReplyBody(
                    reportType = LandStatReportType.TOP_SCRIPTS,
                    requestFlags = 0L,
                    totalObjectCount = 3,
                    entries = listOf(
                        LandStatEntry(103L, taskC, 201f, 45f, 31f, 0.314f, "Security Orb Pro", "Aria Linden"),
                    ),
                    includeExtended = false,
                )
                grid.sendPacket(Msg.LandStatReply, batch2)
                val fullState = session.landStatReport.awaitFirst(what = "completed LandStat batch") {
                    !it.isLoading && it.entries.size == 3
                }
                assertEquals(3, fullState.totalObjectCount)
                assertTrue(fullState.hasReceivedReply)

                // Return task by UUID without object in SceneStore
                assertTrue(session.returnLandStatTask(taskId = taskA, taskLocalId = 101L, parcelLocalId = 7))
                val returnTaskPkt = received.awaitFirst(what = "ParcelReturnObjects with TaskIDs") {
                    it.messageId == Msg.ParcelReturnObjects
                }
                val retReader = WireReader(returnTaskPkt.body)
                val _ = retReader.uuid() // AgentID
                val _ = retReader.uuid() // SessionID
                assertEquals(7, retReader.s32())
                assertEquals(16L, retReader.u32())
                assertEquals(0, retReader.u8()) // OwnerIDs
                assertEquals(1, retReader.u8()) // TaskIDs
                assertEquals(taskA, retReader.uuid())

                // Return task by local ID fallback without object in SceneStore
                assertTrue(session.returnLandStatTask(taskId = Messages.NULL_UUID, taskLocalId = 999L, parcelLocalId = 0))
                val deRezPkt = received.awaitFirst(what = "DeRezObject fallback") {
                    it.messageId == Msg.DeRezObject
                }
                assertEquals(Msg.DeRezObject, deRezPkt.messageId)

                // Disconnect clears cached LandStat and covenant state
                session.logout()
                val _ = session.state.awaitFirst(what = "disconnected state") { it == ConnectionState.DISCONNECTED }
                assertTrue(session.landStatReport.value.entries.isEmpty())
                assertFalse(session.landStatReport.value.isLoading)
                assertFalse(session.landStatReport.value.hasReceivedReply)
                assertNull(session.estateCovenant.value)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    private fun buildLandStatReplyBody(
        reportType: LandStatReportType,
        requestFlags: Long,
        totalObjectCount: Int,
        entries: List<LandStatEntry>,
        includeExtended: Boolean,
    ): ByteArray {
        val w = WireWriter()
            .u32(reportType.code)
            .u32(requestFlags)
            .u32(totalObjectCount.toLong())
            .u8(entries.size)
        for (e in entries) {
            w.u32(e.taskLocalId)
                .uuid(e.taskId)
                .f32(e.locationX)
                .f32(e.locationY)
                .f32(e.locationZ)
                .f32(e.score)
                .str1(e.taskName)
                .str1(e.ownerName)
        }
        if (includeExtended) {
            w.u8(entries.size)
            for (e in entries) {
                w.f32(e.timeStamp ?: 0f)
                    .f32(e.monoScore ?: 0f)
                    .s32(e.publicUrls ?: 0)
            }
        }
        return w.toByteArray()
    }
}
