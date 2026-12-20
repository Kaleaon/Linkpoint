package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.TestSignal
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.ClientAoController
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostAoLifecycleTest {

    private class CapturingUdpSim : AutoCloseable {
        private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
            soTimeout = 50
        }
        private val running = AtomicBoolean(true)
        val agentAnimations = CopyOnWriteArrayList<List<Pair<UUID, Boolean>>>()
        val packetSignal = TestSignal()
        val port: Int get() = socket.localPort

        private val readerThread = thread(isDaemon = true, name = "ao-lifecycle-udp-capture") {
            val buf = ByteArray(4096)
            while (running.get()) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
                val packet = runCatching { PacketCodec.decode(dp.data, dp.length) }.getOrNull() ?: continue
                if (packet.messageId == Msg.AgentAnimation) {
                    val r = WireReader(packet.body)
                    val _ = r.uuid() // AgentID
                    val _ = r.uuid() // SessionID
                    val count = r.u8()
                    val updates = List(count) {
                        val animId = r.uuid()
                        val start = r.u8() != 0
                        animId to start
                    }
                    val _ = agentAnimations.add(updates)
                    packetSignal.signal()
                }
            }
        }

        override fun close() {
            running.set(false)
            socket.close()
            readerThread.join(500)
        }
    }

    private fun createHost(name: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("ao_lifecycle_${name}_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp, DeviceTierDefaults.STANDARD))
    }

    @Suppress("UNCHECKED_CAST")
    private fun sessionStateFlow(host: ViewerHost): MutableStateFlow<ConnectionState> {
        val field = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        return field.get(host.session) as MutableStateFlow<ConnectionState>
    }

    @Suppress("UNCHECKED_CAST")
    private fun sessionRegionFlow(host: ViewerHost): MutableStateFlow<RegionInfo?> {
        val field = host.session.javaClass.getDeclaredField("_region").apply { isAccessible = true }
        return field.get(host.session) as MutableStateFlow<RegionInfo?>
    }

    private fun aoController(host: ViewerHost): ClientAoController {
        val field = host.javaClass.getDeclaredField("aoController").apply { isAccessible = true }
        return field.get(host) as ClientAoController
    }

    private fun invokeEvaluateAoNow(host: ViewerHost) {
        val method = host.javaClass.getDeclaredMethod("evaluateAoNow", Boolean::class.javaPrimitiveType).apply {
            isAccessible = true
        }
        val _ = method.invoke(host, false)
    }

    private suspend fun attachConnectedCircuit(
        host: ViewerHost,
        sim: CapturingUdpSim,
        scope: CoroutineScope,
        regionHandle: Long = 0x1000_0000_0000_0001L,
        agentId: UUID = UUID.randomUUID(),
        sessionId: UUID = UUID.randomUUID(),
    ): Pair<Circuit, UUID> {
        val circuit = Circuit(
            scope = scope,
            remote = InetSocketAddress("127.0.0.1", sim.port),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuit.start()
        host.session.javaClass.getDeclaredField("agentIdBacking").apply {
            isAccessible = true
            set(host.session, agentId)
        }
        host.session.javaClass.getDeclaredField("sessionIdBacking").apply {
            isAccessible = true
            set(host.session, sessionId)
        }
        host.session.javaClass.getDeclaredField("circuit").apply {
            isAccessible = true
            set(host.session, circuit)
        }
        sessionRegionFlow(host).value = RegionInfo(name = "AoTestSim", access = 13, handle = regionHandle)
        sessionStateFlow(host).value = ConnectionState.CONNECTED
        withTimeout(10_000L) {
            val _ = host.bugReporter.breadcrumbRevision.first {
                host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                    crumb.category == "session"
                }?.message == "Connection state -> CONNECTED"
            }
        }
        return circuit to agentId
    }

    private fun configureStandAo(host: ViewerHost, standAssetId: UUID, standName: String = "Hero Stand") {
        val stand = AoAnimEntry(itemId = UUID.randomUUID(), assetId = standAssetId, name = standName)
        val set = AoSet(
            id = "main",
            name = "Main AO",
            slots = mapOf(AoSlot.STAND to listOf(stand)),
            standCycleSeconds = 60,
        )
        host.aoProfile.value = AoProfile(enabled = false, activeSetId = "main", sets = listOf(set))
        host.setAoEnabled(true)
    }

    /**
     * Event-driven await: re-evaluates [predicate] on every AO runtime/profile,
     * connection-state, simulator-epoch, or captured-packet emission instead of
     * wall-clock polling (NoWallClockPollingGuardrailTest).
     */
    private suspend fun awaitCondition(
        host: ViewerHost,
        sim: CapturingUdpSim,
        what: () -> String,
        timeoutMs: Long = 10_000L,
        predicate: () -> Boolean,
    ) {
        try {
            withTimeout(timeoutMs) {
                merge(
                    host.aoRuntime,
                    host.aoProfile,
                    host.session.state,
                    host.session.simulatorAnimationEpoch,
                    sim.packetSignal.version,
                ).first { predicate() }
            }
        } catch (_: TimeoutCancellationException) {
            assertTrue("Timed out after ${timeoutMs}ms waiting for ${what()}", predicate())
        }
    }

    @Test
    fun disconnectAndReconnectInvalidatesAoAndEmitsFreshStartPacketForSameAndNewRegion() = runBlocking {
        val host = createHost("disconnect_reconnect")
        val standId = UUID.randomUUID()
        val circuitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        configureStandAo(host, standId, "Reconnect Stand")
        CapturingUdpSim().use { sim ->
            val (circuit, _) = attachConnectedCircuit(host, sim, circuitScope, regionHandle = 0x1111_0000L)
            try {
                awaitCondition(host, sim, { "initial AO start (runtime=${host.aoRuntime.value}, packets=${sim.agentAnimations})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.any { it == listOf(standId to true) }
                }
                val startCountBeforeDrop = sim.agentAnimations.count { it == listOf(standId to true) }
                assertTrue(startCountBeforeDrop >= 1)

                // Transition to RECONNECTING: local AO tracking and telemetry clear without stop packets.
                sessionStateFlow(host).value = ConnectionState.RECONNECTING
                awaitCondition(host, sim, { "RECONNECTING invalidation (playing=${aoController(host).currentPlayingAssetId()}, runtime=${host.aoRuntime.value})" }) {
                    aoController(host).currentPlayingAssetId() == null &&
                        host.aoRuntime.value.playingAssetId == null &&
                        host.aoRuntime.value.playingName == null
                }
                assertFalse(
                    "Leaving CONNECTED must not emit AgentAnimation stop packets",
                    sim.agentAnimations.any { updates -> updates.any { !it.second } },
                )

                // Reconnect to the SAME region handle -> fresh AgentAnimation start packet is emitted.
                sessionStateFlow(host).value = ConnectionState.CONNECTED
                awaitCondition(host, sim, { "same-region reconnect start (starts=${sim.agentAnimations.count { it == listOf(standId to true) }}, before=$startCountBeforeDrop, runtime=${host.aoRuntime.value})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.count { it == listOf(standId to true) } > startCountBeforeDrop
                }
                val startCountAfterSameRegionReconnect = sim.agentAnimations.count { it == listOf(standId to true) }

                // Transition to DISCONNECTED -> clears local state and telemetry without stop packets.
                sessionStateFlow(host).value = ConnectionState.DISCONNECTED
                awaitCondition(host, sim, { "DISCONNECTED invalidation (playing=${aoController(host).currentPlayingAssetId()}, runtime=${host.aoRuntime.value})" }) {
                    aoController(host).currentPlayingAssetId() == null &&
                        host.aoRuntime.value.playingAssetId == null &&
                        host.aoRuntime.value.playingName == null
                }
                assertFalse(
                    "DISCONNECTED must not emit AgentAnimation stop packets",
                    sim.agentAnimations.any { updates -> updates.any { !it.second } },
                )

                // Reconnect to a NEW region handle -> fresh AgentAnimation start packet is emitted.
                sessionRegionFlow(host).value = RegionInfo(name = "AoTestSim2", access = 13, handle = 0x2222_0000L)
                sessionStateFlow(host).value = ConnectionState.CONNECTED
                awaitCondition(host, sim, { "new-region reconnect start (starts=${sim.agentAnimations.count { it == listOf(standId to true) }}, before=$startCountAfterSameRegionReconnect, runtime=${host.aoRuntime.value})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.count { it == listOf(standId to true) } > startCountAfterSameRegionReconnect
                }
            } finally {
                host.scope.cancel()
                circuit.close()
                circuitScope.cancel()
            }
        }
    }

    @Test
    fun teleportLocalWithUnchangedRegionHandleIncrementsEpochAndReappliesActiveAo() = runBlocking {
        val host = createHost("teleport_local")
        val standId = UUID.randomUUID()
        val regionHandle = 0x3333_0000L
        val circuitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        configureStandAo(host, standId, "Skybox Stand")
        CapturingUdpSim().use { sim ->
            val (circuit, agentId) = attachConnectedCircuit(host, sim, circuitScope, regionHandle = regionHandle)
            try {
                awaitCondition(host, sim, { "initial AO start before TeleportLocal (runtime=${host.aoRuntime.value})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.any { it == listOf(standId to true) }
                }
                val epochBefore = host.session.simulatorAnimationEpoch.value
                val startsBefore = sim.agentAnimations.count { it == listOf(standId to true) }

                // Deliver a real Incoming.TeleportLocal packet with unchanged region.handle.
                val tpBody = WireWriter()
                    .uuid(agentId)
                    .u32(0) // locationId
                    .vec3(128f, 128f, 500f)
                    .vec3(1f, 0f, 0f)
                    .u32(0) // teleportFlags
                    .toByteArray()
                val onMessage = host.session.javaClass.getDeclaredMethod(
                    "onMessage",
                    Received::class.java,
                    Boolean::class.javaPrimitiveType,
                ).apply { isAccessible = true }
                val _ = onMessage.invoke(host.session, Received(Msg.TeleportLocal, tpBody), true)

                assertEquals(regionHandle, host.session.region.value?.handle)
                assertEquals(epochBefore + 1L, host.session.simulatorAnimationEpoch.value)
                awaitCondition(host, sim, { "AO re-applied after TeleportLocal (starts=${sim.agentAnimations.count { it == listOf(standId to true) }}, before=$startsBefore)" }) {
                    sim.agentAnimations.count { it == listOf(standId to true) } > startsBefore &&
                        host.aoRuntime.value.playingAssetId == standId
                }
            } finally {
                host.scope.cancel()
                circuit.close()
                circuitScope.cancel()
            }
        }
    }

    @Test
    fun connectedAnimationExplorerSingleStopClearsMatchingAoWithoutDisablingOrImmediateRestart() = runBlocking {
        val host = createHost("explorer_single_stop")
        val standId = UUID.randomUUID()
        val unrelatedAnimId = UUID.randomUUID()
        val sourceObjectId = UUID.randomUUID()
        val circuitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        configureStandAo(host, standId, "Explorer Stand")
        CapturingUdpSim().use { sim ->
            val (circuit, _) = attachConnectedCircuit(host, sim, circuitScope, regionHandle = 0x4444_0000L)
            try {
                awaitCondition(host, sim, { "initial AO start before Explorer stop (runtime=${host.aoRuntime.value})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.any { it == listOf(standId to true) }
                }

                // 1. Stopping an unrelated animation leaves AO tracking and profile intact.
                val unrelatedRes = host.stopSingleAnimationForExplorer(unrelatedAnimId)
                assertTrue(unrelatedRes.success)
                assertEquals(standId, aoController(host).currentPlayingAssetId())
                assertEquals(standId, host.aoRuntime.value.playingAssetId)
                assertEquals("Explorer Stand", host.aoRuntime.value.playingName)
                assertTrue(host.aoProfile.value.enabled)

                // 2. Stopping the active AO clip clears matching tracking/telemetry without disabling AO
                //    and without immediately re-emitting a start packet.
                val startsBeforeStop = sim.agentAnimations.count { it == listOf(standId to true) }
                val stopRes = host.stopSingleAnimationForExplorer(standId)
                assertTrue(stopRes.success)
                assertNull(aoController(host).currentPlayingAssetId())
                assertNull(host.aoRuntime.value.playingAssetId)
                assertNull(host.aoRuntime.value.playingName)
                assertTrue("Stopping a single animation must preserve aoProfile.enabled", host.aoProfile.value.enabled)
                awaitCondition(host, sim, { "stop packet emitted for Explorer stop (packets=${sim.agentAnimations})" }) {
                    sim.agentAnimations.any { it == listOf(standId to false) }
                }
                delay(100L)
                assertEquals(
                    "Explorer stop must not immediately restart the stopped AO clip",
                    startsBeforeStop,
                    sim.agentAnimations.count { it == listOf(standId to true) },
                )

                // 3. Next evaluateAoNow() resumes AO playback cleanly.
                invokeEvaluateAoNow(host)
                awaitCondition(host, sim, { "AO resumed after evaluateAoNow (runtime=${host.aoRuntime.value})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.count { it == listOf(standId to true) } == startsBeforeStop + 1
                }

                // 4. stopAndRevokeAnimationSourceForExplorer behaves identically for matching AO clip.
                val startsBeforeRevoke = sim.agentAnimations.count { it == listOf(standId to true) }
                val revokeRes = host.stopAndRevokeAnimationSourceForExplorer(standId, sourceObjectId)
                assertTrue(revokeRes.success)
                assertNull(aoController(host).currentPlayingAssetId())
                assertNull(host.aoRuntime.value.playingAssetId)
                assertNull(host.aoRuntime.value.playingName)
                assertTrue(host.aoProfile.value.enabled)
                delay(100L)
                assertEquals(
                    startsBeforeRevoke,
                    sim.agentAnimations.count { it == listOf(standId to true) },
                )

                invokeEvaluateAoNow(host)
                awaitCondition(host, sim, { "AO resumed after stopAndRevoke (runtime=${host.aoRuntime.value})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.count { it == listOf(standId to true) } == startsBeforeRevoke + 1
                }
            } finally {
                host.scope.cancel()
                circuit.close()
                circuitScope.cancel()
            }
        }
    }

    @Test
    fun staleEvaluateAoNowWhileReconnectingOrDisconnectedDoesNotRepopulateAoState() = runBlocking {
        val host = createHost("stale_evaluate_while_disconnected")
        val standId = UUID.randomUUID()
        val circuitScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        configureStandAo(host, standId, "Stale Eval Stand")
        CapturingUdpSim().use { sim ->
            val (circuit, _) = attachConnectedCircuit(host, sim, circuitScope, regionHandle = 0x5555_0000L)
            try {
                awaitCondition(host, sim, { "initial AO start (runtime=${host.aoRuntime.value}, packets=${sim.agentAnimations})" }) {
                    host.aoRuntime.value.playingAssetId == standId &&
                        sim.agentAnimations.any { it == listOf(standId to true) }
                }

                // Transition to RECONNECTING and wait for invalidation.
                sessionStateFlow(host).value = ConnectionState.RECONNECTING
                awaitCondition(host, sim, { "RECONNECTING invalidation (playing=${aoController(host).currentPlayingAssetId()}, runtime=${host.aoRuntime.value})" }) {
                    aoController(host).currentPlayingAssetId() == null &&
                        host.aoRuntime.value.playingAssetId == null &&
                        host.aoRuntime.value.playingName == null
                }
                val packetsAfterReconnecting = sim.agentAnimations.size

                // A lagging evaluateAoNow() call during RECONNECTING must be a no-op.
                invokeEvaluateAoNow(host)
                assertNull(aoController(host).currentPlayingAssetId())
                assertNull(host.aoRuntime.value.playingAssetId)
                assertNull(host.aoRuntime.value.playingName)
                assertEquals(packetsAfterReconnecting, sim.agentAnimations.size)

                // Same guarantee when DISCONNECTED.
                sessionStateFlow(host).value = ConnectionState.DISCONNECTED
                awaitCondition(host, sim, { "DISCONNECTED state observed" }) {
                    host.session.state.value == ConnectionState.DISCONNECTED
                }
                invokeEvaluateAoNow(host)
                assertNull(aoController(host).currentPlayingAssetId())
                assertNull(host.aoRuntime.value.playingAssetId)
                assertNull(host.aoRuntime.value.playingName)
                assertEquals(packetsAfterReconnecting, sim.agentAnimations.size)
            } finally {
                host.scope.cancel()
                circuit.close()
                circuitScope.cancel()
            }
        }
    }
}
