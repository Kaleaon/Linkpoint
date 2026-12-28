package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ScriptRunStatus
import app.linkpoint.core.model.ScriptTarget
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.GridCapabilityProfile
import app.linkpoint.core.net.GridPlatform
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class ScriptTargetAndSluaProtocolTest {

    @Test
    fun gridCapabilityProfileDetectsSluaSupportAndWireTargetFromSimulatorFeatures() {
        val sluaBooleanProfile = GridCapabilityProfile.fromSessionData(
            grid = Grid.ADITI,
            seedCapabilityUrl = "https://sim.aditi.lindenlab.com/seed",
            capabilities = mapOf("UpdateScriptTask" to "https://sim.aditi.lindenlab.com/cap/ust"),
            simulatorFeatures = mapOf("SLuaEnabled" to true),
        )
        assertTrue(sluaBooleanProfile.supportsSlua)
        assertEquals("luau", sluaBooleanProfile.sluaTargetWireValue)
        assertEquals(
            listOf(ScriptTarget.MONO, ScriptTarget.LSL2, ScriptTarget.SLUA),
            sluaBooleanProfile.supportedScriptTargets,
        )

        val sluaListProfile = GridCapabilityProfile.fromSessionData(
            grid = Grid.ADITI,
            seedCapabilityUrl = "https://sim.aditi.lindenlab.com/seed",
            capabilities = emptyMap(),
            simulatorFeatures = mapOf("SupportedScriptTargets" to listOf("mono", "lsl2", "slua")),
        )
        assertTrue(sluaListProfile.supportsSlua)
        assertEquals("slua", sluaListProfile.sluaTargetWireValue)

        val legacyOpenSimProfile = GridCapabilityProfile.fromSessionData(
            grid = Grid.OSGRID,
            seedCapabilityUrl = "http://osgrid.example/seed",
            capabilities = emptyMap(),
            simulatorFeatures = mapOf("OpenSimExtras" to mapOf("say-range" to "20")),
        )
        assertEquals(GridPlatform.OPENSIM, legacyOpenSimProfile.platform)
        assertFalse(legacyOpenSimProfile.supportsSlua)
        assertEquals(listOf(ScriptTarget.MONO, ScriptTarget.LSL2), legacyOpenSimProfile.supportedScriptTargets)
    }

    @Test
    fun scriptRunningReplyUdpWireDecodingRemainsStrictlyCompatible() {
        val objectId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val itemId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val buf = ByteBuffer.allocate(34).order(ByteOrder.BIG_ENDIAN)
        buf.putLong(objectId.mostSignificantBits)
        buf.putLong(objectId.leastSignificantBits)
        buf.putLong(itemId.mostSignificantBits)
        buf.putLong(itemId.leastSignificantBits)
        buf.put(1.toByte()) // running = true
        buf.put(0.toByte()) // mono = false

        val decoded = Messages.parse(Msg.ScriptRunningReply, buf.array())
        assertTrue(decoded is Incoming.ScriptRunningReply)
        val reply = decoded as Incoming.ScriptRunningReply
        assertEquals(objectId, reply.objectId)
        assertEquals(itemId, reply.itemId)
        assertTrue(reply.running)
        assertFalse(reply.mono)

        val legacyStatus = ScriptRunStatus(objectId, itemId, running = true, mono = false)
        assertEquals(ScriptTarget.LSL2, legacyStatus.target)
    }

    @Test
    fun saveTaskScriptAndSaveAgentScriptSerializeMonoLsl2AndSluaTargets() = runBlocking {
        val taskId = UUID.fromString("77777777-aaaa-4bbb-8ccc-777777777777")
        val itemId = UUID.fromString("88888888-aaaa-4bbb-8ccc-888888888888")
        val newAssetId = UUID.fromString("99999999-aaaa-4bbb-8ccc-999999999999")
        val updateTaskCap = "http://fake.local/cap/update-script-task"
        val updateAgentCap = "http://fake.local/cap/update-script-agent"
        val simFeaturesCap = "http://fake.local/cap/sim-features"
        val uploaderUrl = "http://fake.local/upload/script"

        val recordedTaskTargets = mutableListOf<String>()
        val recordedAgentTargets = mutableListOf<String>()

        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                simFeaturesCap -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("SLuaEnabled" to true)).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://127.0.0.1/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "UpdateScriptTask" to updateTaskCap,
                            "UpdateScriptAgent" to updateAgentCap,
                            "SimulatorFeatures" to simFeaturesCap,
                        ),
                    ).toByteArray(),
                )

                updateTaskCap -> {
                    val req = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    recordedTaskTargets += req["target"]?.toString().orEmpty()
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to uploaderUrl, "state" to "upload")).toByteArray(),
                    )
                }

                updateAgentCap -> {
                    val req = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    recordedAgentTargets += req["target"]?.toString().orEmpty()
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to uploaderUrl, "state" to "upload")).toByteArray(),
                    )
                }

                uploaderUrl -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "state" to "complete",
                            "compiled" to true,
                            "errors" to emptyList<String>(),
                            "new_asset" to newAssetId,
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(fakeHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                val loginResult = LoginResult(
                    agentId = sim.agent.toString(),
                    sessionId = UUID.randomUUID().toString(),
                    secureSessionId = "",
                    circuitCode = 99,
                    simIp = "127.0.0.1",
                    simPort = sim.socket.localPort,
                    seedCapability = "http://127.0.0.1/seed",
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
                session.connect(loginResult)
                val _ = session.capabilities.awaitState(what = "script caps") {
                    it["UpdateScriptTask"] == updateTaskCap && it["UpdateScriptAgent"] == updateAgentCap
                }
                val _ = session.gridCapabilityProfile.awaitState(what = "deferred SimulatorFeatures SLua flag") {
                    it.supportsSlua
                }
                assertTrue(session.gridCapabilityProfile.value.supportsSlua)

                val monoRes = session.saveTaskScript(taskId, itemId, "default { state_entry() {} }", target = ScriptTarget.MONO)
                val lsl2Res = session.saveTaskScript(taskId, itemId, "default { state_entry() {} }", target = ScriptTarget.LSL2)
                val sluaRes = session.saveTaskScript(taskId, itemId, "ll.Say(0, 'hi')", target = ScriptTarget.SLUA)
                val legacyRes = session.saveTaskScript(taskId, itemId, "default { state_entry() {} }", isMono = false)

                assertTrue(monoRes.compiled)
                assertTrue(lsl2Res.compiled)
                assertTrue(sluaRes.compiled)
                assertTrue(legacyRes.compiled)
                assertEquals(listOf("mono", "lsl2", "luau", "lsl2"), recordedTaskTargets)

                val agentMono = session.saveAgentScript(itemId, "default { state_entry() {} }", target = ScriptTarget.MONO)
                val agentLsl2 = session.saveAgentScript(itemId, "default { state_entry() {} }", target = ScriptTarget.LSL2)
                val agentSlua = session.saveAgentScript(itemId, "ll.Say(0, 'hi')", target = ScriptTarget.SLUA)
                val agentLegacy = session.saveAgentScript(itemId, "default { state_entry() {} }", isMono = false)

                assertTrue(agentMono.compiled)
                assertTrue(agentLsl2.compiled)
                assertTrue(agentSlua.compiled)
                assertTrue(agentLegacy.compiled)
                assertEquals(listOf("mono", "lsl2", "luau", "lsl2"), recordedAgentTargets)

                // Verify saving SLUA records ScriptTarget.SLUA in scriptRunningStates and survives a
                // legacy UDP ScriptRunningReply(mono = false).
                val _ = session.saveTaskScript(taskId, itemId, "ll.Say(0, 'hi')", target = ScriptTarget.SLUA, running = true)
                val savedStatus = session.scriptRunningStates.value[taskId to itemId]
                assertNotNull(savedStatus)
                assertEquals(ScriptTarget.SLUA, savedStatus!!.target)
                assertFalse(savedStatus.mono)

                val replyBytes = ByteArrayOutputStream().apply {
                    val bb = ByteBuffer.allocate(34).order(ByteOrder.BIG_ENDIAN)
                    bb.putLong(taskId.mostSignificantBits)
                    bb.putLong(taskId.leastSignificantBits)
                    bb.putLong(itemId.mostSignificantBits)
                    bb.putLong(itemId.leastSignificantBits)
                    bb.put(0.toByte()) // running = false
                    bb.put(0.toByte()) // mono = false
                    write(bb.array())
                }.toByteArray()
                sim.inject(Outgoing(Msg.ScriptRunningReply, replyBytes, reliable = true))
                val _ = session.scriptRunningStates.awaitState(what = "ScriptRunningReply updates running flag") {
                    it[taskId to itemId]?.running == false
                }
                assertEquals(ScriptTarget.SLUA, session.scriptRunningStates.value[taskId to itemId]?.target)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
