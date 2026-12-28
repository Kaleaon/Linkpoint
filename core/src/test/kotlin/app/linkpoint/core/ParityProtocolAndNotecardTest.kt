package app.linkpoint.core

import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.NotecardParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParityProtocolAndNotecardTest {

    @Test
    fun notecardParserDecodesLindenV2AndExtractsSlurls() {
        val body = "Welcome to Linkpoint!\nVisit secondlife://Ahern/128/64/25 or hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/24.\nAlso check https://maps.secondlife.com/secondlife/Help%20Island%20Public/90/90/22\n"
        val utf8Len = body.toByteArray(Charsets.UTF_8).size
        val header = """
            Linden text version 2
            {
            LLEmbeddedItems version 1
            {
            count 0
            }
            Text length $utf8Len
        """.trimIndent()
        val container = "$header\n$body}".toByteArray(Charsets.UTF_8)

        val parsed = NotecardParser.parseText(container)
        assertEquals(body, parsed)

        val slurls = NotecardParser.extractSlurls(parsed)
        assertEquals(3, slurls.size)
        assertEquals("Ahern", slurls[0].region)
        assertEquals(128, slurls[0].x)
        assertEquals("Wright Plaza", slurls[1].region)
        assertEquals("grid.osgrid.org:8002", slurls[1].gridHost)
        assertEquals("Help Island Public", slurls[2].region)

        val plain = "Plain OpenSim notecard with secondlife:///app/teleport/Sandbox/10/20/30".toByteArray(Charsets.UTF_8)
        assertEquals("Plain OpenSim notecard with secondlife:///app/teleport/Sandbox/10/20/30", NotecardParser.parseText(plain))
        assertEquals("Sandbox", NotecardParser.extractSlurls(NotecardParser.parseText(plain)).first().region)
    }

    @Test
    fun objectInspectBuyAndRenameCodecsEncodeAndDecodeCleanly() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val creatorId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()

        val selectPkt = Messages.objectSelect(agentId, sessionId, listOf(42L, 43L))
        assertEquals(Msg.ObjectSelect, selectPkt.id)
        val sr = WireReader(selectPkt.body)
        assertEquals(agentId, sr.uuid())
        assertEquals(sessionId, sr.uuid())
        assertEquals(2, sr.u8())
        assertEquals(42L, sr.u32())
        assertEquals(43L, sr.u32())

        val buyPkt = Messages.objectBuy(agentId, sessionId, localId = 777L, saleType = 2, salePrice = 50)
        assertEquals(Msg.ObjectBuy, buyPkt.id)
        val br = WireReader(buyPkt.body)
        assertEquals(agentId, br.uuid())
        assertEquals(sessionId, br.uuid())
        br.uuid()
        br.uuid() // group, category
        assertEquals(1, br.u8())
        assertEquals(777L, br.u32())
        assertEquals(2, br.u8())
        assertEquals(50, br.s32())

        val namePkt = Messages.objectName(agentId, sessionId, 777L, "Neon Crate")
        assertEquals(Msg.ObjectName, namePkt.id)
        val nr = WireReader(namePkt.body)
        nr.uuid()
        nr.uuid()
        assertEquals(1, nr.u8())
        assertEquals(777L, nr.u32())
        assertEquals("Neon Crate", nr.str1())

        val propsBytes = WireWriter()
            .u8(1)
            .uuid(objId).uuid(creatorId).uuid(ownerId).uuid(UUID(0L, 0L))
            .u64(1_700_000_000L)
            .u32(0x7FFFFFFFL).u32(0x0000E000L).u32(0L).u32(0L).u32(0x0000A000L)
            .s32(0).u8(2).s32(25)
            .u8(0).u8(0).u8(0)
            .u32(0).s16(1)
            .uuid(UUID(0L, 0L)).uuid(UUID(0L, 0L)).uuid(UUID(0L, 0L)).uuid(ownerId)
            .str1("Retro Sign")
            .str1("Glowing shop sign")
            .str1("Read Me")
            .str1("")
            .bin1(ByteArray(0))
            .toByteArray()

        val parsed = Messages.parse(Msg.ObjectProperties, propsBytes) as Incoming.ObjectProperties
        assertEquals(1, parsed.items.size)
        val info = parsed.items[0]
        assertEquals(objId, info.objectId)
        assertEquals(creatorId, info.creatorId)
        assertEquals("Retro Sign", info.name)
        assertEquals("Glowing shop sign", info.description)
        assertEquals("Read Me", info.touchName)
        assertTrue(info.isForSale)
        assertEquals(25, info.salePrice)
        assertEquals("Copy", info.saleTypeLabel)
    }

    @Test
    fun avatarAppearanceAndWearablePacketsEncodeCorrectly() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val params = byteArrayOf(128.toByte(), 200.toByte(), 45.toByte())

        val appPkt = Messages.agentSetAppearance(
            agentId,
            sessionId,
            serialNum = 9L,
            size = Vec3(0.45f, 0.6f, 1.82f),
            visualParams = params,
            hoverZ = -1.10f,
        )
        assertEquals(Msg.AgentSetAppearance, appPkt.id)
        assertTrue("AgentSetAppearance must remain zero-coded", appPkt.zeroCoded)
        val r = WireReader(appPkt.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(9L, r.u32())
        r.vec3()
        assertEquals(0, r.u8()) // WearableData
        assertEquals(0, r.bin2().size) // empty TextureEntry
        assertEquals(3, r.u8())
        assertEquals(128, r.u8())
        assertEquals(200, r.u8())
        assertEquals(45, r.u8())
        // Trailing 12-byte AppearanceHover LLVector3(0f, 0f, hoverZ)
        assertEquals(12, r.remaining)
        val hover = r.vec3()
        assertEquals(0f, hover[0], 1e-6f)
        assertEquals(0f, hover[1], 1e-6f)
        assertEquals(-1.10f, hover[2], 1e-5f)
        assertEquals(0, r.remaining)

        // Clamping beyond [-2.0f, +2.0f] and default hoverZ = 0f
        val clampedHighPkt = Messages.agentSetAppearance(
            agentId,
            sessionId,
            serialNum = 10L,
            size = Vec3(0.45f, 0.6f, 1.82f),
            visualParams = params,
            hoverZ = 3.5f,
        )
        val rh = WireReader(clampedHighPkt.body)
        rh.uuid()
        rh.uuid()
        rh.u32()
        rh.vec3()
        rh.u8()
        rh.bin2()
        val vpCount = rh.u8()
        repeat(vpCount) { rh.u8() }
        val clampedHover = rh.vec3()
        assertEquals(0f, clampedHover[0], 1e-6f)
        assertEquals(0f, clampedHover[1], 1e-6f)
        assertEquals(2.0f, clampedHover[2], 1e-5f)
        assertEquals(0, rh.remaining)

        val item1 = UUID.randomUUID()
        val wearPkt = Messages.agentIsNowWearing(agentId, sessionId, listOf(item1 to 4))
        assertEquals(Msg.AgentIsNowWearing, wearPkt.id)
        val wr = WireReader(wearPkt.body)
        wr.uuid()
        wr.uuid()
        assertEquals(1, wr.u8())
        assertEquals(item1, wr.uuid())
        assertEquals(4, wr.u8())
    }

    @Test
    fun groupProfileNoticesActivateAndLeaveCodecsRoundTrip() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val noticeId = UUID.randomUUID()

        val act = Messages.activateGroup(agentId, sessionId, groupId)
        assertEquals(Msg.ActivateGroup, act.id)
        val ar = WireReader(act.body)
        assertEquals(agentId, ar.uuid())
        assertEquals(sessionId, ar.uuid())
        assertEquals(groupId, ar.uuid())

        val profBytes = WireWriter()
            .uuid(agentId).uuid(groupId)
            .str1("Linkpoint Builders")
            .str2("Open source creators group.")
            .bool(true).str1("Engineer").u64(0L)
            .uuid(UUID(0L, 0L)).uuid(agentId)
            .s32(0).bool(true).s32(0).s32(42).s32(3)
            .bool(true).bool(false)
            .toByteArray()
        val prof = (Messages.parse(Msg.GroupProfileReply, profBytes) as Incoming.GroupProfileReply).profile
        assertEquals("Linkpoint Builders", prof.name)
        assertEquals("Open source creators group.", prof.charter)
        assertEquals("Engineer", prof.memberTitle)
        assertEquals(42, prof.memberCount)
        assertTrue(prof.openEnrollment)

        val noticeListBytes = WireWriter()
            .uuid(agentId).uuid(groupId).u8(1)
            .uuid(noticeId).u32(1_700_000_123L)
            .str2("Tester Resident").str2("Weekly Meet").bool(false).u8(0)
            .toByteArray()
        val listReply = Messages.parse(Msg.GroupNoticesListReply, noticeListBytes) as Incoming.GroupNoticesListReply
        assertEquals(groupId, listReply.groupId)
        assertEquals(1, listReply.notices.size)
        assertEquals(noticeId, listReply.notices[0].noticeId)
        assertEquals("Weekly Meet", listReply.notices[0].subject)
        assertFalse(listReply.notices[0].hasAttachment)

        val leaveBytes = WireWriter().uuid(agentId).uuid(groupId).bool(true).toByteArray()
        val leaveReply = Messages.parse(Msg.LeaveGroupReply, leaveBytes) as Incoming.LeaveGroupReply
        assertEquals(groupId, leaveReply.groupId)
        assertTrue(leaveReply.success)
    }
}
