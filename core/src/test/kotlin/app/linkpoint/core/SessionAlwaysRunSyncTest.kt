package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class SessionAlwaysRunSyncTest {

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 101,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Runner",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun alwaysRunFlags(sim: FakeSim): List<Boolean> = sim.packets
        .filter { it.first == Msg.SetAlwaysRun }
        .map { (_, body) ->
            val r = WireReader(body)
            r.uuid() // agentId
            r.uuid() // sessionId
            r.bool()
        }

    @Test
    fun transientFastMovementSyncsSetAlwaysRunOnTransitionsWithoutOverwritingUserPreference() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertFalse(session.alwaysRun.value)

                // Normal walking must not emit SetAlwaysRun.
                session.setMovement(forward = 1, strafe = 0, fast = false)
                delay(80)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                // Pushing joystick into run detent emits SetAlwaysRun(true) exactly once
                // and must NOT overwrite persistent user alwaysRun.
                repeat(4) {
                    session.setMovement(forward = 1, strafe = 0, fast = true)
                }
                val _ = sim.awaitState(what = "1st SetAlwaysRun") { alwaysRunFlags(it).takeIf { f -> f.isNotEmpty() } }
                delay(80)
                assertEquals(listOf(true), alwaysRunFlags(sim))
                assertFalse("Transient fast movement must not overwrite persistent alwaysRun", session.alwaysRun.value)
                assertTrue(session.locomotion.value.isRunning)

                // Easing back to walk emits SetAlwaysRun(false) exactly once.
                repeat(3) {
                    session.setMovement(forward = 1, strafe = 0, fast = false)
                }
                val _ = sim.awaitState(what = "2nd SetAlwaysRun") { alwaysRunFlags(it).takeIf { f -> f.size >= 2 } }
                delay(80)
                assertEquals(listOf(true, false), alwaysRunFlags(sim))
                assertFalse(session.locomotion.value.isRunning)

                // Stopping movement while fast=true still clears transient run state.
                session.setMovement(forward = 1, strafe = 0, fast = true)
                val _ = sim.awaitState(what = "3rd SetAlwaysRun") { alwaysRunFlags(it).takeIf { f -> f.size >= 3 } }
                session.setMovement(forward = 0, strafe = 0, fast = true)
                val _ = sim.awaitState(what = "4th SetAlwaysRun") { alwaysRunFlags(it).takeIf { f -> f.size >= 4 } }
                delay(80)
                assertEquals(listOf(true, false, true, false), alwaysRunFlags(sim))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun persistentAlwaysRunSurvivesTransientFastReleaseAndDisconnectClearsTransientState() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(login(sim))

                // Enable persistent Always Run -> sends SetAlwaysRun(true) once.
                session.setAlwaysRun(true)
                val _ = sim.awaitState(what = "persistent SetAlwaysRun(true)") { alwaysRunFlags(it).takeIf { f -> f.size == 1 } }
                assertEquals(listOf(true), alwaysRunFlags(sim))
                assertTrue(session.alwaysRun.value)

                // Enter and release joystick run detent -> persistent Always Run stays true; no SetAlwaysRun(false) emitted.
                session.setMovement(forward = 1, strafe = 0, fast = true)
                session.setMovement(forward = 0, strafe = 0, fast = false)
                delay(80)
                assertEquals(listOf(true), alwaysRunFlags(sim))
                assertTrue(session.alwaysRun.value)

                // Turn off persistent Always Run -> sends SetAlwaysRun(false) once.
                session.setAlwaysRun(false)
                val _ = sim.awaitState(what = "persistent SetAlwaysRun(false)") { alwaysRunFlags(it).takeIf { f -> f.size == 2 } }
                assertEquals(listOf(true, false), alwaysRunFlags(sim))
                assertFalse(session.alwaysRun.value)

                // Start transient run, then logout -> transient run state is cleared on disconnect.
                session.setMovement(forward = 1, strafe = 0, fast = true)
                val _ = sim.awaitState(what = "transient SetAlwaysRun(true)") { alwaysRunFlags(it).takeIf { f -> f.size == 3 } }
                session.logout()
                assertEquals(ConnectionState.DISCONNECTED, session.state.value)

                // Reconnect and walk normally -> no stale SetAlwaysRun(true) from previous session.
                sim.packets.clear()
                session.connect(login(sim))
                session.setMovement(forward = 1, strafe = 0, fast = false)
                delay(80)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun setAlwaysRunEnabledBeforeConnectFinishesFlushesOnceConnected() = runBlocking {
        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            try {
                // Enable Always Run before connect() reaches CONNECTED.
                session.setAlwaysRun(true)
                assertTrue(session.alwaysRun.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertTrue(session.alwaysRun.value)

                val flags = sim.awaitState(what = "SetAlwaysRun(true) on CONNECTED") {
                    alwaysRunFlags(it).takeIf { f -> f.isNotEmpty() }
                }
                assertEquals(listOf(true), flags)

                // Subsequent movement ticks must not emit redundant SetAlwaysRun(true) packets.
                session.setMovement(forward = 1, strafe = 0, fast = false)
                delay(80)
                assertEquals(listOf(true), alwaysRunFlags(sim))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun setAlwaysRunToggledDuringReconnectingFlushesOnRecoveryToConnected() = runBlocking {
        FakeSim("ReconnectAlwaysRunSim").use { sim ->
            val fakeMono = AtomicLong(1_000L)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(
                http = http,
                scope = scope,
                monotonicClock = fakeMono::get,
                reconnectProbeMs = 200L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                // Phase 1: Toggle Always Run ON while RECONNECTING -> flushes SetAlwaysRun(true) on CONNECTED.
                val clientsBeforeFirst = sim.distinctClients
                sim.silent = true
                val handoverOnJob = scope.launch { session.probeOrReconnectAfterHandover() }
                val _ = sim.awaitState(what = "first handover probe client") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeFirst + 1 }
                }
                fakeMono.addAndGet(250L)
                val _ = session.state.awaitState(what = "RECONNECTING (enable)") { it == ConnectionState.RECONNECTING }
                val _ = sim.awaitState(what = "first handover retry client") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeFirst + 2 }
                }

                session.setAlwaysRun(true)
                assertTrue(session.alwaysRun.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                sim.silent = false
                sim.inject(Messages.completePingCheck(0))
                handoverOnJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val enabledFlags = sim.awaitState(what = "SetAlwaysRun(true) after recovery") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(true) }
                }
                assertEquals(listOf(true), enabledFlags)

                // Phase 2: Toggle Always Run OFF while RECONNECTING -> flushes SetAlwaysRun(false) on CONNECTED.
                sim.packets.clear()
                val clientsBeforeSecond = sim.distinctClients
                sim.silent = true
                val handoverOffJob = scope.launch { session.probeOrReconnectAfterHandover() }
                val _ = sim.awaitState(what = "second handover probe client") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeSecond + 1 }
                }
                fakeMono.addAndGet(250L)
                val _ = session.state.awaitState(what = "RECONNECTING (disable)") { it == ConnectionState.RECONNECTING }
                val _ = sim.awaitState(what = "second handover retry client") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeSecond + 2 }
                }

                session.setAlwaysRun(false)
                assertFalse(session.alwaysRun.value)
                // No SetAlwaysRun(false) may flush while RECONNECTING. A stale
                // SetAlwaysRun(true) retransmit is not a flush: the phase-1 packet is
                // reliable, and if its ack had not been processed before this phase's
                // rebinds, Circuit retransmits it from the rebound socket (a real
                // simulator dedupes by sequence; FakeSim records every datagram).
                assertTrue(
                    "SetAlwaysRun(false) must not flush while RECONNECTING: ${alwaysRunFlags(sim)}",
                    alwaysRunFlags(sim).all { it },
                )

                sim.silent = false
                sim.inject(Messages.completePingCheck(0))
                handoverOffJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val disabledFlags = sim.awaitState(what = "SetAlwaysRun(false) after recovery") {
                    alwaysRunFlags(it).takeIf { f -> f.lastOrNull() == false }
                }
                assertEquals(false, disabledFlags.last())
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun preRebindPacketsDrainedWhileReconnectingDoNotRecoverOrFlushSetAlwaysRun() = runBlocking {
        FakeSim("StalePreRebindSim").use { sim ->
            val fakeMono = AtomicLong(1_000L)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(
                http = http,
                scope = scope,
                monotonicClock = fakeMono::get,
                reconnectProbeMs = 200L,
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                val clientsBefore = sim.distinctClients
                sim.silent = true
                val handoverJob = scope.launch { session.probeOrReconnectAfterHandover() }
                val _ = sim.awaitState(what = "first handover probe client") {
                    it.distinctClients.takeIf { c -> c >= clientsBefore + 1 }
                }
                fakeMono.addAndGet(250L)
                val _ = session.state.awaitState(what = "RECONNECTING state") { it == ConnectionState.RECONNECTING }
                val _ = sim.awaitState(what = "handover retry client") {
                    it.distinctClients.takeIf { c -> c >= clientsBefore + 2 }
                }

                val activeCircuit = requireNotNull(session.currentCircuit)
                assertEquals(0L, activeCircuit.lastReceivedOnCurrentSocketAt)

                session.setAlwaysRun(true)
                assertTrue(session.alwaysRun.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                // Simulate a stale pre-rebind packet draining from Circuit.messages while
                // lastReceivedOnCurrentSocketAt is still 0L on the rebound socket.
                val staleChatBody = WireWriter()
                    .str1("StaleSender")
                    .uuid(UUID.randomUUID())
                    .uuid(UUID.randomUUID())
                    .u8(1) // sourceType = agent
                    .u8(1) // chatType = normal say
                    .u8(1) // audible
                    .vec3(128f, 128f, 25f)
                    .str2("pre-rebind-stale")
                    .toByteArray()
                assertTrue(activeCircuit.emitMessageForTest(Received(Msg.ChatFromSimulator, staleChatBody)))
                val _ = session.chat.awaitState(what = "stale pre-rebind chat processed") { list ->
                    list.any { it.text == "pre-rebind-stale" }
                }

                // The collector must have processed the message without ending RECONNECTING
                // or flushing SetAlwaysRun(true) before a packet arrives on the rebound socket.
                assertEquals(ConnectionState.RECONNECTING, session.state.value)
                assertEquals(0L, activeCircuit.lastReceivedOnCurrentSocketAt)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                // Once the simulator answers on the rebound socket, recovery completes and flushes SetAlwaysRun(true).
                sim.silent = false
                sim.inject(Messages.completePingCheck(0))
                handoverJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                assertTrue(activeCircuit.lastReceivedOnCurrentSocketAt != 0L)
                val enabledFlags = sim.awaitState(what = "SetAlwaysRun(true) after rebound socket reply") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(true) }
                }
                assertEquals(listOf(true), enabledFlags)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun rlvaAlwaysRunAndTempRunLocksClearActiveRunBlockInputsAndMakeAutopilotWalk() = runBlocking {
        FakeSim("RlvaRunSim").use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
            val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val notices = session.notices.recordIn(scope)
            try {
                session.connect(login(sim))
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                // Start running persistently and moving forward so FAST_AT and SetAlwaysRun(true) are active.
                session.setAlwaysRun(true)
                session.setMovement(forward = 1, strafe = 0, fast = false)
                val _ = sim.awaitState(what = "initial SetAlwaysRun(true)") { alwaysRunFlags(it).takeIf { f -> f == listOf(true) } }
                assertTrue(session.alwaysRun.value)
                assertTrue(session.locomotion.value.isRunning)

                // Helper to inject an RLVa owner-say packet from an object owned by the avatar.
                fun injectOwnerSay(objId: UUID, cmd: String) {
                    val body = app.linkpoint.core.net.WireWriter()
                        .str1("Restrictor")
                        .uuid(objId)
                        .uuid(sim.agent)
                        .u8(2) // sourceType = object
                        .u8(8) // chatType = owner say
                        .u8(1) // audible
                        .vec3(128f, 128f, 25f)
                        .str2(cmd)
                        .toByteArray()
                    sim.inject(app.linkpoint.core.net.Outgoing(Msg.ChatFromSimulator, body, reliable = true))
                }

                // 1. @alwaysrun=n immediately clears _alwaysRun, strips FAST_* flags, and sends SetAlwaysRun(false).
                val controllerId = UUID.randomUUID()
                injectOwnerSay(controllerId, "@alwaysrun=n")
                val _ = session.rlvaRestrictions.awaitState(what = "alwaysrun restriction active") { !session.rlva.canAlwaysRun() }
                val _ = session.locomotion.awaitState(what = "locomotion.isRunning cleared after @alwaysrun=n") { !it.isRunning }
                assertFalse("Owner-say @alwaysrun=n must clear alwaysRun immediately", session.alwaysRun.value)
                assertFalse("Owner-say @alwaysrun=n must clear locomotion.isRunning", session.locomotion.value.isRunning)
                val _ = sim.awaitState(what = "SetAlwaysRun(false) after @alwaysrun=n") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(true, false) }
                }

                // Attempting to re-enable Always Run is rejected with a ViewerNotice.Error.
                session.setAlwaysRun(true)
                assertFalse(session.alwaysRun.value)
                val _ = notices.awaitStateValue(what = "RLVa alwaysrun error notice") { list ->
                    list.filterIsInstance<app.linkpoint.core.model.ViewerNotice.Error>().firstOrNull {
                        it.text == "Always Run is restricted by RLVa"
                    }
                }

                // 2. While only @alwaysrun=n is active, transient sprint still works until @temprun=n arrives.
                session.setMovement(forward = 1, strafe = 0, fast = true)
                val _ = sim.awaitState(what = "SetAlwaysRun(true) for transient sprint") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(true, false, true) }
                }
                assertTrue(session.locomotion.value.isRunning)

                // @temprun=n immediately clears active transient sprint and emits SetAlwaysRun(false).
                injectOwnerSay(controllerId, "@temprun=n")
                val _ = session.rlvaRestrictions.awaitState(what = "temprun restriction active") { !session.rlva.canTempRun() }
                val _ = session.locomotion.awaitState(what = "locomotion.isRunning cleared after @temprun=n") { !it.isRunning }
                assertFalse("Owner-say @temprun=n must clear locomotion.isRunning", session.locomotion.value.isRunning)
                val _ = sim.awaitState(what = "SetAlwaysRun(false) after @temprun=n") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(true, false, true, false) }
                }

                // Manual setMovement(fast = true) walks instead of running while @temprun=n is active.
                session.setMovement(forward = 1, strafe = 0, fast = true)
                delay(80)
                assertFalse(session.locomotion.value.isRunning)
                assertEquals(listOf(true, false, true, false), alwaysRunFlags(sim))

                // 3. Autopilot to a distant target (> 8 m) walks instead of running under @temprun=n.
                session.setAgentPositionForTest(app.linkpoint.core.scene.Vec3(128f, 128f, 25f))
                assertTrue(session.startAutoPilotTo(150f, 128f, 25f, label = "Far Point"))
                assertEquals(1, session.locomotion.value.forward)
                assertFalse("Autopilot must walk instead of sprinting under @temprun=n", session.locomotion.value.isRunning)
                delay(80)
                assertEquals(listOf(true, false, true, false), alwaysRunFlags(sim))
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
