package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.EstateAccessDeltaFlags
import app.linkpoint.core.model.EstateAccessListFlags
import app.linkpoint.core.model.EstateOwnerReply
import app.linkpoint.core.model.RegionFlags
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class RegionEstateAdminTest {

    @Test
    fun capsWantedIncludesEstateChangeInfo() {
        assertTrue("EstateChangeInfo" in Caps.WANTED)
    }

    @Test
    fun requestRegionInfoEncodesLow141WithAgentData() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val packet = Messages.requestRegionInfo(agentId, sessionId)

        assertEquals(Msg.RequestRegionInfo, packet.id)
        assertEquals(141, Msg.RequestRegionInfo and 0xFFFF)
        assertTrue(packet.reliable)

        val r = WireReader(packet.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(0, r.remaining)
    }

    @Test
    fun regionInfoDecodesFullAndMinimalPayloads() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val flags = RegionFlags.BLOCK_TERRAFORM or RegionFlags.NO_FLY or RegionFlags.DISABLE_SCRIPTS
        val extFlags = flags or RegionFlags.BLOCK_FLYOVER

        val fullBody = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .str1("Aurelia Private Estate")
            .u32(42L) // EstateID
            .u32(10L) // ParentEstateID
            .u32(flags) // RegionFlags
            .u8(21) // SimAccess (Moderate)
            .u8(40) // MaxAgents
            .f32(1.0f) // BillableFactor
            .f32(1.5f) // ObjectBonusFactor
            .f32(20.0f) // WaterHeight
            .f32(4.0f) // TerrainRaiseLimit
            .f32(-4.0f) // TerrainLowerLimit
            .s32(2) // PricePerMeter
            .s32(0) // RedirectGridX
            .s32(0) // RedirectGridY
            .bool(true) // UseEstateSun
            .f32(12.5f) // SunHour
            // RegionInfo2
            .str1("023")
            .str1("Full Region")
            .u32(60L) // MaxAgents32
            .u32(100L) // HardMaxAgents
            .u32(20_000L) // HardMaxObjects
            // RegionInfo3 (variable count = 1)
            .u8(1)
            .u64(extFlags)
            .toByteArray()

        val full = Messages.parse(Msg.RegionInfo, fullBody) as Incoming.RegionInfo
        assertEquals(142, Msg.RegionInfo and 0xFFFF)
        assertEquals("Aurelia Private Estate", full.simName)
        assertEquals(42L, full.estateId)
        assertEquals(10L, full.parentEstateId)
        assertEquals(flags, full.regionFlags)
        assertEquals(extFlags, full.regionFlagsExtended)
        assertEquals(21, full.simAccess)
        assertEquals(40, full.maxAgents)
        assertEquals(60, full.maxAgents32)
        assertEquals(60, full.effectiveMaxAgents)
        assertEquals(1.5f, full.objectBonusFactor, 1e-5f)
        assertEquals(20.0f, full.waterHeight, 1e-5f)
        assertEquals("Full Region", full.productName)
        assertEquals(100, full.hardMaxAgents)
        assertEquals(20_000, full.hardMaxObjects)

        // Minimal OpenSim-style payload without RegionInfo2/RegionInfo3
        val minimalBody = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .str1("OpenSim Sandbox")
            .u32(100L)
            .u32(100L)
            .u32(RegionFlags.ALLOW_DAMAGE)
            .u8(13)
            .u8(25)
            .f32(1.0f)
            .f32(2.0f)
            .f32(20.0f)
            .f32(4.0f)
            .f32(-4.0f)
            .s32(0)
            .s32(0)
            .s32(0)
            .bool(false)
            .f32(6.0f)
            .toByteArray()

        val minimal = Messages.parse(Msg.RegionInfo, minimalBody) as Incoming.RegionInfo
        assertEquals("OpenSim Sandbox", minimal.simName)
        assertEquals(100L, minimal.estateId)
        assertEquals(25, minimal.effectiveMaxAgents)
        assertEquals(2.0f, minimal.objectBonusFactor, 1e-5f)
        assertEquals(0L, minimal.regionFlagsExtended)
    }

    @Test
    fun estateOwnerMessageDecodesAllFiveReplyMethods() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val covenantId = UUID.randomUUID()
        val u1 = UUID.randomUUID()
        val u2 = UUID.randomUUID()
        val g1 = UUID.randomUUID()
        val b1 = UUID.randomUUID()
        val m1 = UUID.randomUUID()

        fun decode(method: String, params: List<String>): Incoming.EstateOwnerMessage {
            val out = Messages.estateOwnerMessage(agentId, sessionId, method, params)
            return Messages.parse(Msg.EstateOwnerMessage, out.body) as Incoming.EstateOwnerMessage
        }

        // 1. estateupdateinfo
        val estateFlags = RegionFlags.EXTERNALLY_VISIBLE or RegionFlags.ALLOW_DIRECT_TELEPORT or RegionFlags.ALLOW_VOICE
        val updateMsg = decode(
            "estateupdateinfo",
            listOf(
                "Aurelia Private Estate",
                ownerId.toString(),
                "42",
                estateFlags.toString(),
                "12288", // 12.0 * 1024
                "10",
                covenantId.toString(),
                "1700000000",
                "0",
                "abuse@aurelia.test",
            ),
        )
        val updateReply = updateMsg.reply as EstateOwnerReply.EstateUpdateInfo
        assertEquals("Aurelia Private Estate", updateReply.estateName)
        assertEquals(ownerId, updateReply.estateOwnerId)
        assertEquals(42L, updateReply.estateId)
        assertEquals(estateFlags, updateReply.estateFlags)
        assertEquals(12.0f, updateReply.sunHour, 1e-4f)
        assertEquals(10L, updateReply.parentEstateId)
        assertEquals(covenantId, updateReply.covenantId)
        assertEquals(1700000000L, updateReply.covenantTimestamp)
        assertEquals("abuse@aurelia.test", updateReply.abuseEmail)

        // 2. setaccess (SL 6-int header + combined flags)
        val combinedFlags = EstateAccessListFlags.ALLOWED_AGENTS or
            EstateAccessListFlags.ALLOWED_GROUPS or
            EstateAccessListFlags.BANNED_AGENTS or
            EstateAccessListFlags.MANAGERS
        val accessMsg = decode(
            "setaccess",
            listOf("42", combinedFlags.toString(), "2", "1", "1", "1", u1.toString(), u2.toString(), g1.toString(), b1.toString(), m1.toString()),
        )
        val accessReply = accessMsg.reply as EstateOwnerReply.SetAccess
        assertEquals(42L, accessReply.estateId)
        assertEquals(listOf(u1, u2), accessReply.allowedAgents)
        assertEquals(listOf(g1), accessReply.allowedGroups)
        assertEquals(listOf(b1), accessReply.bannedAgents)
        assertEquals(listOf(m1), accessReply.managers)

        // 3. setmanagers
        val managersMsg = decode("setmanagers", listOf("42", m1.toString()))
        val managersReply = managersMsg.reply as EstateOwnerReply.SetManagers
        assertEquals(42L, managersReply.estateId)
        assertEquals(listOf(m1), managersReply.managers)

        // 4. setallowedgroups
        val groupsMsg = decode("setallowedgroups", listOf("42", g1.toString()))
        val groupsReply = groupsMsg.reply as EstateOwnerReply.SetAllowedGroups
        assertEquals(42L, groupsReply.estateId)
        assertEquals(listOf(g1), groupsReply.allowedGroups)

        // 5. setbanned
        val bannedMsg = decode("setbanned", listOf("42", b1.toString()))
        val bannedReply = bannedMsg.reply as EstateOwnerReply.SetBanned
        assertEquals(42L, bannedReply.estateId)
        assertEquals(listOf(b1), bannedReply.bannedAgents)
    }

    @Test
    fun sessionRetainsRegionFlagsUpdatesEstateStateAndFallsBackWhenCapMissing(): Unit = runBlocking {
        val postedCapBodies = CopyOnWriteArrayList<Pair<String, String>>()
        val eqQueue = ScriptedEventQueue()
        val sim = FakeSim()
        val sessionId = UUID.randomUUID()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val http = object : Http {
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
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> {
                        val caps = linkedMapOf(
                            "EventQueueGet" to "http://cap.test/eq",
                            "EstateChangeInfo" to "http://cap.test/estate-change-info",
                        )
                        HttpResponse(200, Llsd.toXml(caps).toByteArray())
                    }

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    "http://cap.test/estate-change-info" -> {
                        postedCapBodies += url to body.toString(Charsets.UTF_8)
                        HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val session = createTestViewerSession(http = http, scope = scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.connect(
                LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = sessionId.toString(),
                    secureSessionId = "",
                    circuitCode = 202,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "http://cap.test/seed",
                    firstName = "Estate",
                    lastName = "Manager",
                    regionX = 256000,
                    regionY = 256256,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )
            // Wait for the background seed capability fetch to complete so it cannot overwrite
            // setCapabilitiesForTest(emptyMap()) later in the fallback check.
            val _ = session.capabilities.awaitState(what = "EstateChangeInfo cap") { "EstateChangeInfo" in it }
            // Wait for FakeSim's initial RegionHandshake so it cannot arrive asynchronously
            // after the synthetic RegionHandshake below and overwrite regionFlags / isEstateManager.
            val _ = session.region.awaitState(what = "initial FakeSim RegionHandshake") { it?.name == sim.regionName }

            // 1. Dispatch RegionHandshake with regionFlags and verify retention + manager permission
            val handshakeFlags = RegionFlags.BLOCK_TERRAFORM or RegionFlags.NO_FLY
            val handshakeBody = WireWriter()
                .u32(handshakeFlags)
                .u8(21)
                .str1("Aurelia Private Estate")
                .uuid(UUID.randomUUID()) // SimOwner (someone else)
                .bool(true) // IsEstateManager = true
                .f32(20f)
                .toByteArray()
            session.dispatchMessageForTest(Received(Msg.RegionHandshake, handshakeBody))

            val afterHandshake = session.region.value!!
            assertEquals(handshakeFlags, afterHandshake.regionFlags)
            assertTrue(afterHandshake.blockTerraform)
            assertTrue(afterHandshake.blockFly)
            assertTrue(session.canManageEstate())

            // Verify RequestRegionInfo and EstateOwnerMessage("getinfo") were sent on RegionHandshake
            val _ = sim.awaitPacket(Msg.RequestRegionInfo)
            val _ = sim.awaitPacketMatching(what = "EstateOwnerMessage getinfo") { (id, body) ->
                id == Msg.EstateOwnerMessage &&
                    (Messages.parse(Msg.EstateOwnerMessage, body) as? Incoming.EstateOwnerMessage)?.method == "getinfo"
            }

            // 2. Dispatch RegionInfo and verify metadata updates
            val infoFlags = RegionFlags.DISABLE_SCRIPTS or RegionFlags.RESTRICT_PUSHOBJECT
            val infoBody = WireWriter()
                .uuid(sim.agent)
                .uuid(sessionId)
                .str1("Aurelia Private Estate")
                .u32(42L)
                .u32(10L)
                .u32(infoFlags)
                .u8(21)
                .u8(45)
                .f32(1.0f)
                .f32(2.0f)
                .f32(20.0f)
                .f32(4.0f)
                .f32(-4.0f)
                .s32(1)
                .s32(0)
                .s32(0)
                .bool(true)
                .f32(12.0f)
                .toByteArray()
            session.dispatchMessageForTest(Received(Msg.RegionInfo, infoBody))
            val afterInfo = session.region.value!!
            assertEquals(42L, afterInfo.estateId)
            assertEquals(45, afterInfo.maxAgents)
            assertEquals(2.0f, afterInfo.objectBonusFactor, 1e-5f)
            assertEquals(infoFlags, afterInfo.regionFlags)
            assertTrue(afterInfo.disableScripts)
            assertTrue(afterInfo.restrictPushObject)

            // 3. Dispatch incoming EstateOwnerMessage replies and verify reactive StateFlows
            val bannedId = UUID.randomUUID()
            val managerId = UUID.randomUUID()
            val groupId = UUID.randomUUID()
            val allowedId = UUID.randomUUID()

            session.dispatchMessageForTest(
                Received(
                    Msg.EstateOwnerMessage,
                    Messages.estateOwnerMessage(
                        sim.agent,
                        sessionId,
                        "estateupdateinfo",
                        listOf("Aurelia Private Estate", sim.agent.toString(), "42", RegionFlags.EXTERNALLY_VISIBLE.toString()),
                    ).body,
                ),
            )
            assertEquals("Aurelia Private Estate", session.estateSettings.value.estateName)
            assertTrue(session.estateSettings.value.publicAccess)

            session.dispatchMessageForTest(
                Received(
                    Msg.EstateOwnerMessage,
                    Messages.estateOwnerMessage(sim.agent, sessionId, "setbanned", listOf("42", bannedId.toString())).body,
                ),
            )
            session.dispatchMessageForTest(
                Received(
                    Msg.EstateOwnerMessage,
                    Messages.estateOwnerMessage(sim.agent, sessionId, "setmanagers", listOf("42", managerId.toString())).body,
                ),
            )
            session.dispatchMessageForTest(
                Received(
                    Msg.EstateOwnerMessage,
                    Messages.estateOwnerMessage(sim.agent, sessionId, "setallowedgroups", listOf("42", groupId.toString())).body,
                ),
            )
            session.dispatchMessageForTest(
                Received(
                    Msg.EstateOwnerMessage,
                    Messages.estateOwnerMessage(
                        sim.agent,
                        sessionId,
                        "setaccess",
                        listOf("42", EstateAccessListFlags.ALLOWED_AGENTS.toString(), "1", "0", "0", "0", allowedId.toString()),
                    ).body,
                ),
            )
            val access = session.estateAccess.value
            assertTrue(access.loaded)
            assertEquals(listOf(bannedId), access.bannedAgents)
            assertEquals(listOf(managerId), access.managers)
            assertEquals(listOf(groupId), access.allowedGroups)
            assertEquals(listOf(allowedId), access.allowedAgents)

            // 4. Outgoing estateaccessdelta
            sim.packets.clear()
            session.updateEstateAccess(EstateAccessDeltaFlags.BANNED_AGENT_ADD, bannedId)
            val (_, deltaBody) = sim.awaitPacketMatching(what = "EstateOwnerMessage estateaccessdelta") { (id, body) ->
                id == Msg.EstateOwnerMessage &&
                    (Messages.parse(Msg.EstateOwnerMessage, body) as? Incoming.EstateOwnerMessage)?.method == "estateaccessdelta"
            }
            val deltaMsg = Messages.parse(Msg.EstateOwnerMessage, deltaBody) as Incoming.EstateOwnerMessage
            assertEquals("estateaccessdelta", deltaMsg.method)
            assertEquals(listOf(sim.agent.toString(), EstateAccessDeltaFlags.BANNED_AGENT_ADD.toString(), bannedId.toString()), deltaMsg.params)

            // 5. updateEstateInfo uses EstateChangeInfo capability when present
            session.setCapabilitiesForTest(mapOf("EstateChangeInfo" to "http://cap.test/estate-change-info"))
            val capFlags = RegionFlags.EXTERNALLY_VISIBLE or RegionFlags.ALLOW_VOICE
            assertTrue(session.updateEstateInfo("Aurelia Private Estate", capFlags))
            assertEquals(1, postedCapBodies.size)
            val capMap = Llsd.parseXml(postedCapBodies.first().second.toByteArray()).asLlsdMap()!!
            assertEquals("Aurelia Private Estate", capMap["estate_name"])
            assertEquals(true, capMap["is_externally_visible"])
            assertEquals(true, capMap["allow_voice_chat"])

            // 6. updateEstateInfo falls back to UDP estatechangeinfo when capability is missing
            sim.packets.clear()
            session.setCapabilitiesForTest(emptyMap())
            val fallbackFlags = RegionFlags.ALLOW_DIRECT_TELEPORT
            assertTrue(session.updateEstateInfo("OpenSim Estate", fallbackFlags, sunHour = 12f))
            val (_, fallbackBody) = sim.awaitPacketMatching(what = "EstateOwnerMessage estatechangeinfo") { (id, body) ->
                id == Msg.EstateOwnerMessage &&
                    (Messages.parse(Msg.EstateOwnerMessage, body) as? Incoming.EstateOwnerMessage)?.method == "estatechangeinfo"
            }
            val fallbackMsg = Messages.parse(Msg.EstateOwnerMessage, fallbackBody) as Incoming.EstateOwnerMessage
            assertEquals("estatechangeinfo", fallbackMsg.method)
            assertEquals(listOf("OpenSim Estate", fallbackFlags.toString(), "12288"), fallbackMsg.params)

            // 7. canManageEstate is false for regular resident (neither manager nor simOwner)
            session.setRegionForTest(
                RegionInfo(
                    name = "Other Region",
                    access = 13,
                    handle = 1L,
                    simOwner = UUID.randomUUID(),
                    isEstateManager = false,
                ),
            )
            assertFalse(session.canManageEstate())
            // And true when simOwner == selfId even if isEstateManager is false
            session.setRegionForTest(
                RegionInfo(
                    name = "Owned Region",
                    access = 13,
                    handle = 1L,
                    simOwner = sim.agent,
                    isEstateManager = false,
                ),
            )
            assertTrue(session.canManageEstate())

            session.logout()
        } finally {
            eqQueue.close()
            sim.close()
            scope.cancel()
        }
    }
}
