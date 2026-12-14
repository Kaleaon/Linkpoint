package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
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
                sim.ignoreFirstClients = 1
                val handoverOnJob = scope.launch { session.probeOrReconnectAfterHandover() }
                val _ = sim.awaitState(what = "2 distinct clients") { it.distinctClients.takeIf { c -> c >= 2 } }
                fakeMono.addAndGet(250L)
                val _ = session.state.awaitState(what = "RECONNECTING (enable)") { it == ConnectionState.RECONNECTING }

                session.setAlwaysRun(true)
                assertTrue(session.alwaysRun.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                handoverOnJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val enabledFlags = sim.awaitState(what = "SetAlwaysRun(true) after recovery") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(true) }
                }
                assertEquals(listOf(true), enabledFlags)

                // Phase 2: Toggle Always Run OFF while RECONNECTING -> flushes SetAlwaysRun(false) on CONNECTED.
                sim.packets.clear()
                val clientsBeforeSecond = sim.distinctClients
                sim.ignoreFirstClients = 2
                val handoverOffJob = scope.launch { session.probeOrReconnectAfterHandover() }
                val _ = sim.awaitState(what = "rebound client for second handover") {
                    it.distinctClients.takeIf { c -> c >= clientsBeforeSecond + 1 }
                }
                fakeMono.addAndGet(250L)
                val _ = session.state.awaitState(what = "RECONNECTING (disable)") { it == ConnectionState.RECONNECTING }

                session.setAlwaysRun(false)
                assertFalse(session.alwaysRun.value)
                assertEquals(emptyList<Boolean>(), alwaysRunFlags(sim))

                handoverOffJob.join()
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                val disabledFlags = sim.awaitState(what = "SetAlwaysRun(false) after recovery") {
                    alwaysRunFlags(it).takeIf { f -> f == listOf(false) }
                }
                assertEquals(listOf(false), disabledFlags)
            } finally {
                session.logout()
                scope.cancel()
            }
        }
    }
}
