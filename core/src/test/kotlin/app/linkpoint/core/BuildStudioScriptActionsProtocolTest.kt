package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class BuildStudioScriptActionsProtocolTest {

    private class ScriptTaskFakeSim(
        private val taskId: UUID,
        private val taskInventoryText: String,
        private val scriptRunningByItem: Map<UUID, Pair<Boolean, Boolean>> = emptyMap(),
    ) : Closeable {
        val agentId: UUID = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 50 }
        val getScriptRunningCalls = CopyOnWriteArrayList<Pair<UUID, UUID>>()
        val setScriptRunningCalls = CopyOnWriteArrayList<Triple<UUID, UUID, Boolean>>()
        val resetScriptCalls = CopyOnWriteArrayList<Pair<UUID, UUID>>()
        val activityVersion = MutableStateFlow(0)

        @Volatile
        private var running = true

        @Volatile
        private var client: SocketAddress? = null
        private var seq = 0

        private val thread = Thread {
            val buf = ByteArray(4096)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter().uuid(agentId).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1001L * 256L)).u32(0).u16(0).toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter().u32(0).u8(13).str1("ScriptSandbox").uuid(UUID.randomUUID())
                                    .bool(false).f32(20f).f32(1f).uuid(UUID.randomUUID())
                                    .also { w ->
                                        repeat(4) { w.uuid(UUID(0, 0)) }
                                        repeat(4) { w.uuid(UUID(9, it.toLong())) }
                                        repeat(4) { w.f32(10f + it) }
                                        repeat(4) { w.f32(40f) }
                                    }.toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.RequestTaskInventory -> {
                        send(
                            Outgoing(
                                Msg.ReplyTaskInventory,
                                WireWriter().uuid(taskId).s16(1).str1("inv_$taskId.txt").toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.RequestXfer -> {
                        val r = WireReader(p.body)
                        val xferId = r.u64()
                        val rawBytes = taskInventoryText.toByteArray(Charsets.UTF_8)
                        val payload = WireWriter().s32(rawBytes.size).toByteArray() + rawBytes
                        val chunkSize = 900
                        val totalChunks = ((payload.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
                        for (idx in 0 until totalChunks) {
                            val start = idx * chunkSize
                            val end = minOf(payload.size, start + chunkSize)
                            val chunk = payload.copyOfRange(start, end)
                            val isLast = idx == totalChunks - 1
                            val packetField = if (isLast) (idx.toLong() or 0x8000_0000L) else idx.toLong()
                            send(
                                Outgoing(
                                    Msg.SendXferPacket,
                                    WireWriter().u64(xferId).u32(packetField).bin2(chunk).toByteArray(),
                                    true,
                                ),
                            )
                        }
                    }

                    Msg.GetScriptRunning -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // agentId
                        val _ = r.uuid() // sessionId
                        val objId = r.uuid()
                        val itemId = r.uuid()
                        getScriptRunningCalls += (objId to itemId)
                        scriptRunningByItem[itemId]?.let { (isRunning, isMono) ->
                            send(
                                Outgoing(
                                    Msg.ScriptRunningReply,
                                    WireWriter().uuid(objId).uuid(itemId).bool(isRunning).bool(isMono).toByteArray(),
                                    true,
                                ),
                            )
                        }
                        activityVersion.value++
                    }

                    Msg.SetScriptRunning -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // agentId
                        val _ = r.uuid() // sessionId
                        val objId = r.uuid()
                        val itemId = r.uuid()
                        val isRunning = r.bool()
                        setScriptRunningCalls += Triple(objId, itemId, isRunning)
                        activityVersion.value++
                    }

                    Msg.ScriptReset -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // agentId
                        val _ = r.uuid() // sessionId
                        val objId = r.uuid()
                        val itemId = r.uuid()
                        resetScriptCalls += (objId to itemId)
                        activityVersion.value++
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u8(0).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        @Synchronized
        fun send(out: Outgoing, zero: Boolean = false) {
            val dest = client ?: return
            val flags = if (out.reliable) PacketFlags.RELIABLE else 0
            val s = ++seq
            val bytes = if (zero) {
                PacketCodec.encodeZeroCoded(s, flags, out.id, out.body)
            } else {
                PacketCodec.encode(s, flags, out.id, out.body)
            }
            socket.send(DatagramPacket(bytes, bytes.size, dest))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1000)
        }
    }

    private fun loginResult(sim: ScriptTaskFakeSim) = LoginResult(
        agentId = sim.agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 142,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Script",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildTaskInventoryText(
        taskId: UUID,
        ownerId: UUID,
        entries: List<Triple<UUID, String, Boolean>>,
    ): String = buildString {
        appendLine("inv_object\t0")
        appendLine("{")
        appendLine("\tobj_id\t$taskId")
        appendLine("}")
        for ((itemId, name, isScript) in entries) {
            appendLine("inv_item\t0")
            appendLine("{")
            appendLine("\titem_id\t$itemId")
            appendLine("\tparent_id\t$taskId")
            appendLine("\tpermissions 0")
            appendLine("\t{")
            appendLine("\t\tbase_mask\t7fffffff")
            appendLine("\t\towner_mask\t7fffffff")
            appendLine("\t\tcreator_id\t$ownerId")
            appendLine("\t\towner_id\t$ownerId")
            appendLine("\t}")
            appendLine("\tasset_id\t${UUID.randomUUID()}")
            appendLine("\ttype\t${if (isScript) "lsltext" else "notecard"}")
            appendLine("\tinv_type\t${if (isScript) "lsl" else "notecard"}")
            appendLine("\tflags\t00000000")
            appendLine("\tname\t$name|")
            appendLine("\tdesc\tTest item|")
            appendLine("\tcreation_date\t1700000000")
            appendLine("}")
        }
    }

    @Test
    fun loadingTaskInventoryAutomaticallyQueriesScriptRunningStatesAndUpdatesStateFlow() = runBlocking {
        val taskId = UUID.randomUUID()
        val scriptA = UUID.randomUUID()
        val scriptB = UUID.randomUUID()
        val notecard = UUID.randomUUID()
        val raw = buildTaskInventoryText(
            taskId = taskId,
            ownerId = UUID.randomUUID(),
            entries = listOf(
                Triple(scriptA, "Main Controller", true),
                Triple(scriptB, "Backup Timer", true),
                Triple(notecard, "Readme", false),
            ),
        )
        val replies = mapOf(
            scriptA to (true to true),
            scriptB to (false to true),
        )
        ScriptTaskFakeSim(taskId, raw, replies).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http, sc)
            try {
                session.connect(loginResult(sim))
                session.requestTaskInventory(localId = 77L)

                val loaded = session.taskInventoryStates.awaitStateValue(what = "loaded task inventory") { states ->
                    states[taskId] as? TaskInventoryLoadState.Loaded
                }
                assertEquals(3, loaded.items.size)

                val runningStates = session.scriptRunningStates.awaitStateValue(what = "both script running states") { map ->
                    if ((taskId to scriptA) in map && (taskId to scriptB) in map) map else null
                }
                assertEquals(true, runningStates[taskId to scriptA]?.running)
                assertEquals(false, runningStates[taskId to scriptB]?.running)

                val queriedIds = sim.getScriptRunningCalls.map { it.second }.toSet()
                assertEquals(setOf(scriptA, scriptB), queriedIds)
                assertFalse("Notecards must not be queried with GetScriptRunning", notecard in queriedIds)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun automaticScriptRunningQueriesAreBoundedAndPacedForLargeScriptObjects() = runBlocking {
        val taskId = UUID.randomUUID()
        val scripts = (1..10).map { idx -> Triple(UUID.randomUUID(), "Script $idx", true) }
        val raw = buildTaskInventoryText(taskId = taskId, ownerId = UUID.randomUUID(), entries = scripts)
        val replies = scripts.associate { (id, _, _) -> id to (true to true) }

        ScriptTaskFakeSim(taskId, raw, replies).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http, sc).apply {
                maxAutoScriptRunningQueries = 5
                scriptRunningQueryBatchSize = 2
                scriptRunningQueryBatchDelayMs = 5L
            }
            try {
                session.connect(loginResult(sim))
                session.requestTaskInventory(localId = 88L)

                val loaded = session.taskInventoryStates.awaitStateValue(what = "loaded 10-script inventory") { states ->
                    states[taskId] as? TaskInventoryLoadState.Loaded
                }
                assertEquals(10, loaded.items.size)

                val states = session.scriptRunningStates.awaitStateValue(what = "bounded 5 script running replies") { map ->
                    val count = map.keys.count { it.first == taskId }
                    if (count >= 5) map else null
                }
                assertEquals(5, states.keys.count { it.first == taskId })
                assertEquals(5, sim.getScriptRunningCalls.size)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun bulkResetAndSetScriptRunningEmitExpectedUdpPacketsAndUpdateState() = runBlocking {
        val taskId = UUID.randomUUID()
        val scriptA = UUID.randomUUID()
        val scriptB = UUID.randomUUID()
        val raw = buildTaskInventoryText(
            taskId = taskId,
            ownerId = UUID.randomUUID(),
            entries = listOf(
                Triple(scriptA, "Alpha", true),
                Triple(scriptB, "Beta", true),
            ),
        )
        ScriptTaskFakeSim(taskId, raw).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = createTestViewerSession(http, sc)
            try {
                session.connect(loginResult(sim))

                session.setScriptRunning(taskId, scriptA, running = true)
                session.setScriptRunning(taskId, scriptB, running = false)
                session.resetScript(taskId, scriptA)
                session.resetScript(taskId, scriptB)

                val setCalls = sim.activityVersion.awaitStateValue(what = "2 SetScriptRunning packets") {
                    sim.setScriptRunningCalls.takeIf { it.size >= 2 }?.toList()
                }
                val resetCalls = sim.activityVersion.awaitStateValue(what = "2 ScriptReset packets") {
                    sim.resetScriptCalls.takeIf { it.size >= 2 }?.toList()
                }

                assertEquals(
                    listOf(
                        Triple(taskId, scriptA, true),
                        Triple(taskId, scriptB, false),
                    ),
                    setCalls,
                )
                assertEquals(
                    listOf(taskId to scriptA, taskId to scriptB),
                    resetCalls,
                )
                val statusA = session.scriptRunningStates.value[taskId to scriptA]
                val statusB = session.scriptRunningStates.value[taskId to scriptB]
                assertNotNull(statusA)
                assertNotNull(statusB)
                assertTrue(statusA!!.running)
                assertFalse(statusB!!.running)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
