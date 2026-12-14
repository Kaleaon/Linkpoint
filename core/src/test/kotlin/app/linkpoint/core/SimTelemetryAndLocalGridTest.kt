package app.linkpoint.core

import app.linkpoint.core.model.SimStatId
import app.linkpoint.core.model.SimStatsFreshness
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.sim.LocalGridAccountStore
import app.linkpoint.core.sim.LocalGridOarCodec
import app.linkpoint.core.sim.LocalScenePrim
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class SimTelemetryAndLocalGridTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun `SimStats UDP packet encodes and decodes all standard metrics`() {
        val outgoing = Messages.simStats(
            regionX = 1000L,
            regionY = 1001L,
            regionFlags = 0x10L,
            objectCapacity = 15_000L,
            stats = mapOf(
                SimStatId.TIME_DILATION to 0.98f,
                SimStatId.SIM_FPS to 44.5f,
                SimStatId.PHYSICS_FPS to 45.0f,
                SimStatId.AGENTS to 12f,
                SimStatId.ACTIVE_SCRIPTS to 87f,
            ),
        )
        assertEquals(Msg.SimStats, outgoing.id)
        val decoded = Messages.parse(outgoing.id, outgoing.body) as Incoming.SimStats
        assertEquals(1000L, decoded.regionX)
        assertEquals(1001L, decoded.regionY)
        assertEquals(15_000L, decoded.objectCapacity)
        assertEquals(0.98f, decoded.stats[SimStatId.TIME_DILATION] ?: 0f, 0.001f)
        assertEquals(44.5f, decoded.stats[SimStatId.SIM_FPS] ?: 0f, 0.001f)
        assertEquals(45.0f, decoded.stats[SimStatId.PHYSICS_FPS] ?: 0f, 0.001f)
        assertEquals(12f, decoded.stats[SimStatId.AGENTS] ?: 0f, 0.001f)
        assertEquals(87f, decoded.stats[SimStatId.ACTIVE_SCRIPTS] ?: 0f, 0.001f)
    }

    @Test
    fun `ViewerSession throttles SimTelemetry updates to at most once per second`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            assertFalse(session.simTelemetry.value.hasLiveSample)

            assertTrue(
                session.onSimStats(
                    mapOf(SimStatId.SIM_FPS to 45.0f, SimStatId.TIME_DILATION to 1.0f),
                    nowMs = 1_000L,
                ),
            )
            assertEquals(45.0f, session.simTelemetry.value.simFps ?: 0f, 0.01f)
            assertEquals(1.0f, session.simTelemetry.value.timeDilation ?: 0f, 0.01f)

            // Within 1,000 ms window -> throttled
            assertFalse(
                session.onSimStats(
                    mapOf(SimStatId.SIM_FPS to 20.0f, SimStatId.TIME_DILATION to 0.5f),
                    nowMs = 1_500L,
                ),
            )
            assertEquals(45.0f, session.simTelemetry.value.simFps ?: 0f, 0.01f)

            // At +1,000 ms -> accepted
            assertTrue(
                session.onSimStats(
                    mapOf(SimStatId.SIM_FPS to 41.2f, SimStatId.TIME_DILATION to 0.95f),
                    nowMs = 2_000L,
                ),
            )
            assertEquals(41.2f, session.simTelemetry.value.simFps ?: 0f, 0.01f)
            assertEquals(0.95f, session.simTelemetry.value.timeDilation ?: 0f, 0.01f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `SimTelemetry formatSnapshot renders unknown values as em dash`() {
        val empty = SimTelemetry()
        val formattedEmpty = empty.formatSnapshot(null)
        assertTrue(formattedEmpty.contains("Sim FPS: —"))
        assertTrue(formattedEmpty.contains("Ping RTT: —"))

        val live = SimTelemetry(
            simFps = 44.8f,
            timeDilation = 0.99f,
            pingRttMs = 42L,
            packetLossRatio = 0.015f,
            updatedAtMs = 5_000L,
        )
        val formattedLive = live.formatSnapshot("Sandbox")
        assertTrue(formattedLive.contains("Region: Sandbox"))
        assertTrue(formattedLive.contains("Sim FPS: 44.8"))
        assertTrue(formattedLive.contains("Time Dilation: 0.99"))
        assertTrue(formattedLive.contains("Ping RTT: 42 ms"))
        assertTrue(formattedLive.contains("Packet Loss: 1.5%"))
    }

    @Test
    fun `C17 freshness live window stale no-sample and future timestamp`() {
        val t = SimTelemetry(simFps = 45f, updatedAtMs = 10_000L)
        assertEquals(SimStatsFreshness.LIVE, t.freshness(10_000L))
        assertEquals(SimStatsFreshness.LIVE, t.freshness(12_500L))
        assertEquals(SimStatsFreshness.STALE, t.freshness(12_501L))
        assertEquals(SimStatsFreshness.STALE, t.freshness(9_999L)) // clock skew never live
        assertEquals(SimStatsFreshness.NO_SAMPLE, SimTelemetry().freshness(10_000L))
        assertEquals("updated 2s ago", t.ageLabel(12_500L))
        assertEquals("updated 2m ago", t.ageLabel(10_000L + 125_000L))
        assertEquals("age unknown", t.ageLabel(9_999L))
        assertTrue(t.formatSnapshotWithFreshness("Sandbox", 11_000L).contains("SIMSTATS·LIVE"))
        val stale = t.formatSnapshotWithFreshness("Sandbox", 60_000L)
        assertTrue(stale.contains("SIMSTATS·STALE (last-known)"))
        assertTrue(stale.contains("source: SimStats from Sandbox"))
        assertTrue(SimTelemetry().formatSnapshotWithFreshness(null, 1L).contains("NO SAMPLE"))
    }

    @Test
    fun `LocalGridAccountStore creates accounts and resets passwords persistently`() {
        val file = File(tempDir.root, "local-grid/residents.properties")
        val created = LocalGridAccountStore.createAccount(file, "Ada", "Lovelace", "initial-pass")
        assertEquals("Ada Lovelace", created.fullName)
        assertTrue(created.hasCustomPassword)

        val listed = LocalGridAccountStore.listAccounts(file)
        assertEquals(1, listed.size)
        assertEquals(created.id, listed.first().id)

        val updated = LocalGridAccountStore.resetPassword(file, "Ada", "Lovelace", "new-secret")
        assertEquals(created.id, updated.id)
        assertNotNull(updated.passwordHash)
        assertTrue(updated.passwordHash != created.passwordHash)
    }

    @Test
    fun `LocalGridOarCodec round-trips scene prims and region name`() {
        val prims = listOf(
            LocalScenePrim(1, "Plaza Arch", 128f, 130f, 25f, 4f, 1f, 3f),
            LocalScenePrim(2, "Beacon", 132f, 128f, 26.5f, 1.5f, 1.5f, 5f),
        )
        val out = ByteArrayOutputStream()
        val exported = LocalGridOarCodec.exportOar("Dev Sandbox", prims, out)
        assertEquals(2, exported.primCount)
        assertTrue(exported.bytesWritten > 0L)

        val imported = LocalGridOarCodec.importOar(ByteArrayInputStream(out.toByteArray()))
        assertEquals("Dev Sandbox", imported.regionName)
        assertEquals(2, imported.prims.size)
        assertEquals("Plaza Arch", imported.prims[0].name)
        assertEquals(128f, imported.prims[0].x, 0.01f)
        assertEquals("Beacon", imported.prims[1].name)
        assertEquals(5f, imported.prims[1].sz, 0.01f)
    }
}
