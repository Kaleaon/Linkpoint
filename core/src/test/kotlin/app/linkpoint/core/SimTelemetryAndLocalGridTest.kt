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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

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
    fun `SimStats UDP packet encodes and decodes per-subsystem server times`() {
        val outgoing = Messages.simStats(
            regionX = 1000L,
            regionY = 1001L,
            regionFlags = 0L,
            objectCapacity = 20_000L,
            stats = mapOf(
                SimStatId.FRAME_MS to 22.6f,
                SimStatId.NET_TIME to 1.4f,
                SimStatId.PHYSICS_TIME to 2.1f,
                SimStatId.AGENT_TIME to 1.8f,
                SimStatId.IMAGE_TIME to 0.9f,
                SimStatId.SCRIPTS_TIME to 16.4f,
            ),
        )
        val decoded = Messages.parse(outgoing.id, outgoing.body) as Incoming.SimStats
        assertEquals(22.6f, decoded.stats[SimStatId.FRAME_MS] ?: 0f, 0.001f)
        assertEquals(1.4f, decoded.stats[SimStatId.NET_TIME] ?: 0f, 0.001f)
        assertEquals(2.1f, decoded.stats[SimStatId.PHYSICS_TIME] ?: 0f, 0.001f)
        assertEquals(1.8f, decoded.stats[SimStatId.AGENT_TIME] ?: 0f, 0.001f)
        assertEquals(0.9f, decoded.stats[SimStatId.IMAGE_TIME] ?: 0f, 0.001f)
        assertEquals(16.4f, decoded.stats[SimStatId.SCRIPTS_TIME] ?: 0f, 0.001f)
    }

    @Test
    fun `ViewerSession populates per-subsystem server times at 1 Hz throttle interval`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(UrlConnectionHttp(), scope)
            assertTrue(
                session.onSimStats(
                    mapOf(
                        SimStatId.SIM_FPS to 34.2f,
                        SimStatId.TIME_DILATION to 0.84f,
                        SimStatId.FRAME_MS to 22.6f,
                        SimStatId.NET_TIME to 1.4f,
                        SimStatId.PHYSICS_TIME to 2.1f,
                        SimStatId.AGENT_TIME to 1.8f,
                        SimStatId.IMAGE_TIME to 0.9f,
                        SimStatId.SCRIPTS_TIME to 16.4f,
                    ),
                    nowMs = 1_000L,
                ),
            )
            val first = session.simTelemetry.value
            assertEquals(22.6f, first.frameTimeMs ?: 0f, 0.01f)
            assertEquals(1.4f, first.netTimeMs ?: 0f, 0.01f)
            assertEquals(2.1f, first.physicsTimeMs ?: 0f, 0.01f)
            assertEquals(1.8f, first.agentTimeMs ?: 0f, 0.01f)
            assertEquals(0.9f, first.imageTimeMs ?: 0f, 0.01f)
            assertEquals(16.4f, first.scriptsTimeMs ?: 0f, 0.01f)

            // Throttled inside 1s window
            assertFalse(
                session.onSimStats(
                    mapOf(SimStatId.SCRIPTS_TIME to 1.0f),
                    nowMs = 1_500L,
                ),
            )
            assertEquals(16.4f, session.simTelemetry.value.scriptsTimeMs ?: 0f, 0.01f)

            // Accepted at +1s; partial map updates scriptsTimeMs while preserving other server times
            assertTrue(
                session.onSimStats(
                    mapOf(SimStatId.SCRIPTS_TIME to 9.5f),
                    nowMs = 2_000L,
                ),
            )
            val second = session.simTelemetry.value
            assertEquals(9.5f, second.scriptsTimeMs ?: 0f, 0.01f)
            assertEquals(2.1f, second.physicsTimeMs ?: 0f, 0.01f)
            assertEquals(1.4f, second.netTimeMs ?: 0f, 0.01f)
        } finally {
            scope.cancel()
        }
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
    fun `SimTelemetry lastUpdateLabel formats epoch millis in system default timezone and returns null without sample`() {
        assertNull(SimTelemetry(updatedAtMs = 0L).lastUpdateLabel())
        assertNull(SimTelemetry(updatedAtMs = -1_000L).lastUpdateLabel())

        val previousZone = TimeZone.getDefault()
        try {
            val epochMs = Instant.parse("2026-06-15T14:05:09Z").toEpochMilli()
            val telemetry = SimTelemetry(simFps = 45f, updatedAtMs = epochMs)

            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("2026-06-15 14:05:09", telemetry.lastUpdateLabel())

            TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"))
            assertEquals("2026-06-15 16:05:09", telemetry.lastUpdateLabel())
        } finally {
            TimeZone.setDefault(previousZone)
        }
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

    @Test
    fun `LocalGridOarCodec rejects archive exceeding total decompressed byte limit via oversized asset entry`() {
        val compressed = buildGzipTar { tar ->
            writeZeroTarEntry(tar, "assets/padding.bin", LocalGridOarCodec.MAX_TOTAL_DECOMPRESSED_BYTES)
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(compressed))
        }
        assertTrue(ex.message.orEmpty().contains("decompressed size"))
    }

    @Test
    fun `LocalGridOarCodec rejects archive exceeding total decompressed byte limit across multiple entries`() {
        val entrySize = LocalGridOarCodec.MAX_ENTRY_BYTES
        val entriesNeeded = (LocalGridOarCodec.MAX_TOTAL_DECOMPRESSED_BYTES / entrySize).toInt() + 1
        val compressed = buildGzipTar { tar ->
            repeat(entriesNeeded) { idx ->
                writeZeroTarEntry(tar, "assets/chunk_$idx.bin", entrySize)
            }
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(compressed))
        }
        assertTrue(ex.message.orEmpty().contains("decompressed size"))
    }

    @Test
    fun `LocalGridOarCodec rejects archive exceeding maximum tar entry count`() {
        val compressed = buildGzipTar { tar ->
            repeat(LocalGridOarCodec.MAX_TAR_ENTRIES + 1) { idx ->
                writeTarEntry(tar, "assets/item_$idx.bin", ByteArray(0))
            }
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(compressed))
        }
        assertTrue(ex.message.orEmpty().contains("tar entry count"))
    }

    @Test
    fun `LocalGridOarCodec rejects archive exceeding maximum prim count`() {
        val primXml = "<SceneObjectGroup><RootPart><SceneObjectPart><Name>Box</Name></SceneObjectPart></RootPart></SceneObjectGroup>"
            .toByteArray(Charsets.UTF_8)
        val compressed = buildGzipTar { tar ->
            repeat(LocalGridOarCodec.MAX_IMPORT_PRIMS + 1) { idx ->
                writeTarEntry(tar, "objects/prim_$idx.xml", primXml)
            }
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(compressed))
        }
        assertTrue(ex.message.orEmpty().contains("prim count"))
    }

    @Test
    fun `LocalGridOarCodec rejects negative and malformed tar entry sizes`() {
        val negativeSizeOar = buildGzipTar { tar ->
            writeRawTarHeader(tar, "assets/negative.bin", "-0000000001")
        }
        val negativeEx = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(negativeSizeOar))
        }
        assertTrue(negativeEx.message.orEmpty().contains("Negative"))

        val malformedSizeOar = buildGzipTar { tar ->
            writeRawTarHeader(tar, "assets/bad.bin", "00000009999")
        }
        val malformedEx = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(malformedSizeOar))
        }
        assertTrue(malformedEx.message.orEmpty().contains("Invalid"))
    }

    @Test
    fun `LocalGridOarCodec fails fast on crafted OAR with 20000 prims and 64 MiB zero asset`() {
        val primXml = "<SceneObjectGroup><RootPart><SceneObjectPart><Name>Crafted</Name></SceneObjectPart></RootPart></SceneObjectGroup>"
            .toByteArray(Charsets.UTF_8)
        val compressed = buildGzipTar { tar ->
            repeat(20_000) { idx ->
                writeTarEntry(tar, "objects/prim_$idx.xml", primXml)
            }
            writeZeroTarEntry(tar, "assets/padding.bin", 64L * 1024L * 1024L)
        }
        val ex = assertThrows(IllegalArgumentException::class.java) {
            val _ = LocalGridOarCodec.importOar(ByteArrayInputStream(compressed))
        }
        assertNotNull(ex.message)
    }

    private fun buildGzipTar(writer: (OutputStream) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            writer(gz)
            gz.write(ByteArray(1024))
        }
        return out.toByteArray()
    }

    private fun writeTarEntry(out: OutputStream, name: String, data: ByteArray) {
        writeRawTarHeader(out, name, "%011o".format(data.size.toLong()))
        if (data.isNotEmpty()) {
            out.write(data)
            val pad = (512 - data.size % 512) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
    }

    private fun writeZeroTarEntry(out: OutputStream, name: String, size: Long) {
        writeRawTarHeader(out, name, "%011o".format(size))
        val chunk = ByteArray(8192)
        var remaining = size
        while (remaining > 0L) {
            val toWrite = minOf(remaining, chunk.size.toLong()).toInt()
            out.write(chunk, 0, toWrite)
            remaining -= toWrite
        }
        val pad = ((512L - (size % 512L)) % 512L).toInt()
        if (pad > 0) out.write(ByteArray(pad))
    }

    private fun writeRawTarHeader(out: OutputStream, name: String, sizeField: String) {
        val header = ByteArray(512)
        fun put(off: Int, value: String) = value.toByteArray(Charsets.UTF_8).copyInto(header, off)
        put(0, name.take(99))
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "$sizeField\u0000")
        put(136, "00000000000\u0000")
        put(156, "0")
        put(257, "ustar\u000000")
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        put(148, "%06o\u0000 ".format(header.sumOf { it.toInt() and 0xFF }))
        out.write(header)
    }
}
