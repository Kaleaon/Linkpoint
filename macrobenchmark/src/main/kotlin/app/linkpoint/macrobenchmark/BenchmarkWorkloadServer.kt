package app.linkpoint.macrobenchmark

import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PARAMS_RENDER_MATERIAL
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.renderMaterialPayload
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Android-compatible loopback multi-region workload server for `:macrobenchmark`.
 *
 * Mirrors the deterministic canonical workload profiles from `OarWorkloadProfile.CANONICAL`
 * (`sparse-baseline`, `dense-pbr`, `crowded-avatars`, `teleport-churn`) and the loopback
 * HTTP + UDP protocol from `AndroidLoopbackMultiRegionGrid` so `FrameTimingBenchmark` can
 * benchmark both Filament and OpenGL ES across realistic multi-tier scenes without external
 * network dependencies.
 */
internal class BenchmarkWorkloadServer(
    val workload: BenchmarkWorkload,
    private val textureDimension: Int = 64,
    private val advertisedHost: String = "127.0.0.1",
) : AutoCloseable {

    data class WorkloadRegion(
        val index: Int,
        val name: String,
        val gridX: Int,
        val gridY: Int,
        val primTextureIds: List<UUID>,
        val terrainTextureIds: List<UUID>,
        val meshAssetId: UUID,
        val pbrMaterialIds: List<UUID>,
    ) {
        val regionHandle: Long
            get() = ((gridX.toLong() * 256L) shl 32) or (gridY.toLong() * 256L)
    }

    private data class SceneSpec(
        val primCount: Int,
        val meshCount: Int,
        val avatarCount: Int,
        val usePbrMaterials: Boolean,
        val regionCount: Int,
        val textureCountPerRegion: Int,
    )

    private val spec: SceneSpec = when (workload) {
        BenchmarkWorkload.LOCAL,
        BenchmarkWorkload.SPARSE_BASELINE,
        -> SceneSpec(
            primCount = 6,
            meshCount = 1,
            avatarCount = 0,
            usePbrMaterials = false,
            regionCount = 2,
            textureCountPerRegion = 6,
        )

        BenchmarkWorkload.DENSE_PBR -> SceneSpec(
            primCount = 48,
            meshCount = 12,
            avatarCount = 2,
            usePbrMaterials = true,
            regionCount = 2,
            textureCountPerRegion = 12,
        )

        BenchmarkWorkload.CROWDED_AVATARS -> SceneSpec(
            primCount = 12,
            meshCount = 6,
            avatarCount = 24,
            usePbrMaterials = false,
            regionCount = 2,
            textureCountPerRegion = 8,
        )

        BenchmarkWorkload.TELEPORT_CHURN -> SceneSpec(
            primCount = 18,
            meshCount = 4,
            avatarCount = 2,
            usePbrMaterials = true,
            regionCount = 6,
            textureCountPerRegion = 10,
        )
    }

    val agentId: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
    val sessionId: UUID = UUID.fromString("66666666-7777-8888-9999-000000000000")
    val circuitCode: Int = 424242

    val regions: List<WorkloadRegion> = List(spec.regionCount) { idx ->
        WorkloadRegion(
            index = idx,
            name = "Bench ${workload.argValue} %02d".format(idx),
            gridX = 1000 + idx,
            gridY = 1001,
            primTextureIds = List(spec.textureCountPerRegion) { slot ->
                regionUuid(0xB0B0B0B0L, idx, slot + 1)
            },
            terrainTextureIds = List(4) { slot ->
                regionUuid(0xB0B0B0B1L, idx, slot + 1)
            },
            meshAssetId = regionUuid(0xB1B1B1B1L, idx, 1),
            pbrMaterialIds = List(4) { slot ->
                regionUuid(0xB2B2B2B2L, idx, slot + 1)
            },
        )
    }

    private val regionByHandle: Map<Long, WorkloadRegion> = regions.associateBy { it.regionHandle }
    private val regionByLowerName: Map<String, WorkloadRegion> = regions.associateBy { it.name.lowercase() }
    private val textureSeedById: Map<UUID, Int> = buildMap {
        for (region in regions) {
            region.primTextureIds.forEachIndexed { slot, id ->
                put(id, region.index * 37 + slot + 1)
            }
            region.terrainTextureIds.forEachIndexed { slot, id ->
                put(id, region.index * 37 + slot + 19)
            }
        }
    }
    private val meshIds: Set<UUID> = regions.mapTo(HashSet()) { it.meshAssetId }
    private val encodedTextureCache = ConcurrentHashMap<UUID, ByteArray>()
    private val pyramidMeshPayload: ByteArray = buildPyramidLlMesh()

    private lateinit var httpServer: ServerSocket
    private lateinit var udpSocket: DatagramSocket
    private val httpExecutor = Executors.newCachedThreadPool()

    @Volatile private var running: Boolean = false

    @Volatile private var clientAddress: SocketAddress? = null

    @Volatile private var activeRegionIndex: Int = 0
    private val sequenceNumber = AtomicInteger(0)
    private val scenarioGeneration = AtomicInteger(0)
    private val eqPollsByRegion = ConcurrentHashMap<Int, AtomicInteger>()
    private val loginRequestCount = AtomicInteger(0)
    private val seedRequestCount = AtomicInteger(0)
    private val udpPacketsReceived = AtomicInteger(0)

    val loginUrl: String
        get() = "http://$advertisedHost:${httpServer.localPort}/login"

    fun diagnosticSummary(): String = "server(running=$running, loginUrl=$loginUrl, " +
        "httpLogin=${loginRequestCount.get()}, httpSeed=${seedRequestCount.get()}, " +
        "udpRx=${udpPacketsReceived.get()})"

    val activeRegion: WorkloadRegion
        get() = regions[activeRegionIndex.coerceIn(0, regions.lastIndex)]

    fun start(): BenchmarkWorkloadServer {
        httpServer = ServerSocket()
        httpServer.reuseAddress = true
        httpServer.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        udpSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
            soTimeout = 200
        }
        running = true
        Thread(::httpAcceptLoop, "bench-grid-http").apply {
            isDaemon = true
            start()
        }
        Thread(::udpLoop, "bench-grid-udp").apply {
            isDaemon = true
            start()
        }
        return this
    }

    private fun httpAcceptLoop() {
        while (running) {
            val socket = try {
                httpServer.accept()
            } catch (_: IOException) {
                if (!running) return
                continue
            }
            val _ = runCatching {
                httpExecutor.execute { handleHttpClient(socket) }
            }
        }
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val fullTarget = parts[1]
            var contentLength = 0
            while (true) {
                val header = readAsciiLine(input) ?: break
                if (header.isEmpty()) break
                val colon = header.indexOf(':')
                if (colon > 0 && header.substring(0, colon).equals("Content-Length", ignoreCase = true)) {
                    contentLength = header.substring(colon + 1).trim().toIntOrNull() ?: 0
                }
            }
            if (contentLength > 0) {
                val discard = ByteArray(contentLength.coerceAtMost(65_536))
                var remaining = contentLength
                while (remaining > 0) {
                    val read = input.read(discard, 0, remaining.coerceAtMost(discard.size))
                    if (read <= 0) break
                    remaining -= read
                }
            }

            val path = fullTarget.substringBefore('?')
            val query = fullTarget.substringAfter('?', "")
            when (path) {
                "/login" -> {
                    val _ = loginRequestCount.incrementAndGet()
                    writeHttpResponse(s, 200, "text/xml", loginResponseXml().toByteArray(Charsets.UTF_8))
                }

                "/seed" -> {
                    val _ = seedRequestCount.incrementAndGet()
                    val regionParam = query.substringAfter("region=", "").substringBefore('&').toIntOrNull()
                    val eqSuffix = if (regionParam != null) "?region=$regionParam" else ""
                    val base = "http://$advertisedHost:${httpServer.localPort}"
                    val caps = mapOf(
                        "EventQueueGet" to "$base/eq$eqSuffix",
                        "GetTexture" to "$base/tex",
                        "GetMesh2" to "$base/mesh",
                        "ExtEnvironment" to "$base/env",
                    )
                    writeHttpResponse(s, 200, "application/llsd+xml", Llsd.toXml(caps).toByteArray(Charsets.UTF_8))
                }

                "/eq" -> {
                    val eqRegion = query.substringAfter("region=", "").substringBefore('&').toIntOrNull()
                        ?: activeRegionIndex
                    val pollCount = eqPollsByRegion.computeIfAbsent(eqRegion) { AtomicInteger(0) }.getAndIncrement()
                    if (pollCount > 0) {
                        try {
                            Thread.sleep(2500)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                    }
                    val body = Llsd.toXml(mapOf("id" to (pollCount + 1), "events" to emptyList<Any>()))
                        .toByteArray(Charsets.UTF_8)
                    writeHttpResponse(s, 200, "application/llsd+xml", body)
                }

                "/env" -> {
                    val body = mapOf(
                        "environment" to mapOf(
                            "day_length" to 14400,
                            "day_offset" to 0,
                            "day_cycle" to mapOf(
                                "tracks" to listOf(
                                    listOf(mapOf("key_keyframe" to 0.0, "key_name" to "w")),
                                    listOf(mapOf("key_keyframe" to 0.0, "key_name" to "s")),
                                ),
                                "frames" to mapOf(
                                    "w" to mapOf("type" to "water", "water_fog_color" to listOf(0.05, 0.2, 0.3), "water_fog_density" to 2.0),
                                    "s" to mapOf(
                                        "type" to "sky",
                                        "sunlight_color" to listOf(0.73, 0.78, 0.9),
                                        "sun_rotation" to listOf(0.0, -0.5, 0.0, 0.8660254),
                                    ),
                                ),
                            ),
                        ),
                    )
                    writeHttpResponse(s, 200, "application/llsd+xml", Llsd.toXml(body).toByteArray(Charsets.UTF_8))
                }

                "/tex" -> {
                    val idStr = query.substringAfter("texture_id=", "").substringBefore('&')
                    val uuid = runCatching { UUID.fromString(idStr) }.getOrNull()
                    val seed = uuid?.let { textureSeedById[it] }
                    if (uuid == null || seed == null) {
                        writeHttpResponse(s, 404, "text/plain", ByteArray(0))
                    } else {
                        val payload = encodedTextureCache.computeIfAbsent(uuid) { encodeSyntheticJ2k(seed) }
                        writeHttpResponse(s, 200, "image/x-j2c", payload)
                    }
                }

                "/mesh" -> {
                    val idStr = query.substringAfter("mesh_id=", "").substringBefore('&')
                    val uuid = runCatching { UUID.fromString(idStr) }.getOrNull()
                    if (uuid != null && uuid in meshIds) {
                        writeHttpResponse(s, 200, "application/vnd.ll.mesh", pyramidMeshPayload)
                    } else {
                        writeHttpResponse(s, 404, "text/plain", ByteArray(0))
                    }
                }

                else -> writeHttpResponse(s, 404, "text/plain", ByteArray(0))
            }
        }
    }

    private fun writeHttpResponse(socket: Socket, status: Int, contentType: String, body: ByteArray) {
        val reason = if (status == 200) "OK" else "Not Found"
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        try {
            val out = socket.getOutputStream()
            out.write(header)
            if (body.isNotEmpty()) out.write(body)
            out.flush()
        } catch (_: IOException) {
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.US_ASCII.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(Charsets.US_ASCII.name())
    }

    private fun loginResponseXml(): String {
        val start = regions.first()
        val regionX = start.gridX * 256
        val regionY = start.gridY * 256
        val invRoot = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000000")
        return """<?xml version="1.0"?><methodResponse><params><param><value><struct>
            <member><name>login</name><value><string>true</string></value></member>
            <member><name>agent_id</name><value><string>$agentId</string></value></member>
            <member><name>session_id</name><value><string>$sessionId</string></value></member>
            <member><name>secure_session_id</name><value><string>${UUID.randomUUID()}</string></value></member>
            <member><name>circuit_code</name><value><i4>$circuitCode</i4></value></member>
            <member><name>sim_ip</name><value><string>$advertisedHost</string></value></member>
            <member><name>sim_port</name><value><i4>${udpSocket.localPort}</i4></value></member>
            <member><name>seed_capability</name><value><string>http://$advertisedHost:${httpServer.localPort}/seed?region=0</string></value></member>
            <member><name>first_name</name><value><string>Benchmark</string></value></member>
            <member><name>last_name</name><value><string>Resident</string></value></member>
            <member><name>region_x</name><value><i4>$regionX</i4></value></member>
            <member><name>region_y</name><value><i4>$regionY</i4></value></member>
            <member><name>message</name><value><string>Welcome to Linkpoint benchmark workload (${workload.argValue})</string></value></member>
            <member><name>inventory-root</name><value><array><data><value><struct>
              <member><name>folder_id</name><value><string>$invRoot</string></value></member></struct></value></data></array></value></member>
            </struct></value></param></params></methodResponse>"""
    }

    private fun send(message: Outgoing, target: SocketAddress? = clientAddress) {
        val dest = target ?: return
        val encoded = PacketCodec.encode(
            sequenceNumber.incrementAndGet(),
            if (message.reliable) PacketFlags.RELIABLE else 0,
            message.id,
            message.body,
        )
        try {
            udpSocket.send(DatagramPacket(encoded, encoded.size, dest))
        } catch (_: IOException) {
        }
    }

    private fun udpLoop() {
        val buf = ByteArray(2048)
        while (running) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                udpSocket.receive(dp)
                val _ = udpPacketsReceived.incrementAndGet()
                val sender = dp.socketAddress
                val packet = PacketCodec.decode(buf, dp.length)
                if (packet.reliable) {
                    send(Messages.packetAck(listOf(packet.sequence)), sender)
                }
                when (packet.messageId) {
                    Msg.CompleteAgentMovement -> {
                        clientAddress = sender
                        val region = activeRegion
                        val gen = scenarioGeneration.incrementAndGet()
                        Thread({ streamRegionScene(region, gen, sender) }, "bench-scene-${region.index}").apply {
                            isDaemon = true
                            start()
                        }
                    }

                    Msg.AgentWearablesRequest -> {
                        send(
                            Outgoing(
                                Msg.AgentWearablesUpdate,
                                WireWriter().uuid(agentId).uuid(sessionId).u32(1).u8(0).toByteArray(),
                                false,
                            ),
                            sender,
                        )
                    }

                    Msg.MapNameRequest -> {
                        val r = WireReader(packet.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val _ = r.u32()
                        val _ = r.u32()
                        val _ = r.bool()
                        val query = r.str1().trim().lowercase()
                        val matches = regionByLowerName[query]?.let(::listOf)
                            ?: regions.filter { it.name.lowercase().contains(query) }.take(255)
                        val w = WireWriter().uuid(agentId).u32(0L).u8(matches.size)
                        for (region in matches) {
                            val _ = w.u16(region.gridX)
                                .u16(region.gridY)
                                .str1(region.name)
                                .u8(13)
                                .u32(0L)
                                .u8(20)
                                .u8(1)
                                .uuid(UUID(0, 0))
                        }
                        send(Outgoing(Msg.MapBlockReply, w.toByteArray(), true), sender)
                    }

                    Msg.TeleportLocationRequest -> {
                        val r = WireReader(packet.body)
                        val _ = r.uuid()
                        val _ = r.uuid()
                        val handle = r.u64()
                        val target = regionByHandle[handle] ?: activeRegion
                        activeRegionIndex = target.index
                        send(Outgoing(Msg.TeleportStart, WireWriter().u32(0L).toByteArray(), true), sender)
                        send(
                            Outgoing(
                                Msg.TeleportProgress,
                                WireWriter().uuid(agentId).u32(0L).str1("Teleporting to ${target.name}").toByteArray(),
                                true,
                            ),
                            sender,
                        )
                        val ip = InetAddress.getByName(advertisedHost).address
                        val seedUrl = "http://$advertisedHost:${httpServer.localPort}/seed?region=${target.index}"
                        send(
                            Outgoing(
                                Msg.TeleportFinish,
                                WireWriter()
                                    .uuid(agentId)
                                    .u32(0L)
                                    .u8(ip[0].toInt() and 0xFF)
                                    .u8(ip[1].toInt() and 0xFF)
                                    .u8(ip[2].toInt() and 0xFF)
                                    .u8(ip[3].toInt() and 0xFF)
                                    .u8((udpSocket.localPort ushr 8) and 0xFF)
                                    .u8(udpSocket.localPort and 0xFF)
                                    .u64(target.regionHandle)
                                    .str2(seedUrl)
                                    .u8(13)
                                    .u32(0L)
                                    .toByteArray(),
                                true,
                            ),
                            sender,
                        )
                    }

                    Msg.StartPingCheck -> {
                        val pingId = WireReader(packet.body).u8()
                        send(Messages.completePingCheck(pingId), sender)
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agentId).uuid(sessionId).u8(1).uuid(UUID(0, 0)).toByteArray(),
                                false,
                            ),
                            sender,
                        )
                    }
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: IOException) {
                if (!running) return
            } catch (_: Exception) {
                if (!running) return
            }
        }
    }

    private fun streamRegionScene(region: WorkloadRegion, generation: Int, target: SocketAddress) {
        send(
            Outgoing(
                Msg.AgentMovementComplete,
                WireWriter()
                    .uuid(agentId)
                    .uuid(sessionId)
                    .vec3(122f, 122f, 26f)
                    .vec3(1f, 0f, 0f)
                    .u64(region.regionHandle)
                    .u32(0L)
                    .u16(0)
                    .toByteArray(),
                true,
            ),
            target,
        )
        val hs = WireWriter()
            .u32(0L)
            .u8(13)
            .str1(region.name)
            .uuid(UUID(2, region.index.toLong() + 1L))
            .bool(false)
            .f32(20f)
            .f32(1f)
            .uuid(UUID(3, region.index.toLong() + 1L))
        repeat(4) { val _ = hs.uuid(UUID(0, 0)) }
        region.terrainTextureIds.forEach { val _ = hs.uuid(it) }
        listOf(16f, 16f, 18f, 18f).forEach { val _ = hs.f32(it) }
        listOf(24f, 24f, 24f, 24f).forEach { val _ = hs.f32(it) }
        send(Outgoing(Msg.RegionHandshake, hs.toByteArray(), true), target)

        if (generation != scenarioGeneration.get()) return

        val cols = 6
        for (idx in 0 until spec.primCount) {
            if (generation != scenarioGeneration.get()) return
            val texId = region.primTextureIds[idx % region.primTextureIds.size]
            val col = idx % cols
            val row = idx / cols
            val x = 125f + col * 3.2f
            val y = 124f + row * 3.2f
            val z = 25f + (idx % 3) * 1.1f
            val pbrMaterialId = if (spec.usePbrMaterials) {
                region.pbrMaterialIds[idx % region.pbrMaterialIds.size]
            } else {
                null
            }
            send(
                Outgoing(
                    Msg.ObjectUpdate,
                    encodeFullObjectUpdate(
                        localId = 100L + region.index * 200L + idx,
                        fullId = regionUuid(0x12340000L, region.index, idx + 1),
                        pcode = PCode.PRIM,
                        position = Vec3(x, y, z),
                        scale = Vec3(2.0f, 2.0f, 2.0f + (idx % 3) * 0.5f),
                        textureEntry = encodeSingleTextureEntry(texId),
                        meshAssetId = null,
                        pbrMaterialId = pbrMaterialId,
                    ),
                    false,
                ),
                target,
            )
        }

        for (idx in 0 until spec.meshCount) {
            if (generation != scenarioGeneration.get()) return
            val texId = region.primTextureIds[idx % region.primTextureIds.size]
            val angle = (idx.toDouble() / spec.meshCount.coerceAtLeast(1)) * (2.0 * Math.PI)
            val x = 132f + (cos(angle) * 8.0).toFloat()
            val y = 130f + (sin(angle) * 8.0).toFloat()
            val pbrMaterialId = if (spec.usePbrMaterials) {
                region.pbrMaterialIds[idx % region.pbrMaterialIds.size]
            } else {
                null
            }
            send(
                Outgoing(
                    Msg.ObjectUpdate,
                    encodeFullObjectUpdate(
                        localId = 100L + region.index * 200L + 100L + idx,
                        fullId = regionUuid(0x12340001L, region.index, idx + 1),
                        pcode = PCode.PRIM,
                        position = Vec3(x, y, 26f),
                        scale = Vec3(2.8f, 2.8f, 2.8f),
                        textureEntry = encodeSingleTextureEntry(texId),
                        meshAssetId = region.meshAssetId,
                        pbrMaterialId = pbrMaterialId,
                    ),
                    false,
                ),
                target,
            )
        }

        for (idx in 0 until spec.avatarCount) {
            if (generation != scenarioGeneration.get()) return
            val ring = 1 + (idx / 8)
            val angle = ((idx % 8).toDouble() / 8.0) * (2.0 * Math.PI)
            val x = 128f + (cos(angle) * (4.0 * ring)).toFloat()
            val y = 128f + (sin(angle) * (4.0 * ring)).toFloat()
            send(
                Outgoing(
                    Msg.ObjectUpdate,
                    encodeFullObjectUpdate(
                        localId = 5000L + region.index * 100L + idx,
                        fullId = regionUuid(0x12340002L, region.index, idx + 1),
                        pcode = PCode.AVATAR,
                        position = Vec3(x, y, 26f),
                        scale = Vec3(0.45f, 0.6f, 1.85f),
                        textureEntry = ByteArray(0),
                        meshAssetId = null,
                        pbrMaterialId = null,
                    ),
                    false,
                ),
                target,
            )
        }

        send(
            Outgoing(
                Msg.ObjectUpdate,
                encodeFullObjectUpdate(
                    localId = 40L,
                    fullId = agentId,
                    pcode = PCode.AVATAR,
                    position = Vec3(122f, 122f, 26f),
                    scale = Vec3(0.45f, 0.6f, 1.9f),
                    textureEntry = ByteArray(0),
                    meshAssetId = null,
                    pbrMaterialId = null,
                ),
                false,
            ),
            target,
        )
    }

    private fun encodeSyntheticJ2k(seed: Int): ByteArray {
        val w = textureDimension
        val h = textureDimension
        val pixels = ByteArray(w * h * 4) { index ->
            val px = index / 4
            val x = px % w
            val y = px / w
            when (index % 4) {
                0 -> (((x * 4 + seed * 37) xor (y * 3)) and 0xFF).toByte()
                1 -> (((y * 4 + seed * 53) xor (x * 5)) and 0xFF).toByte()
                2 -> ((((x + y) * 3 + seed * 71)) and 0xFF).toByte()
                else -> 0xFF.toByte()
            }
        }
        return J2kEncoder.encodeCodestream(
            pixels = pixels,
            width = w,
            height = h,
            components = 4,
        )
    }

    override fun close() {
        running = false
        val _ = runCatching { udpSocket.close() }
        val _ = runCatching { httpServer.close() }
        val _ = runCatching { httpExecutor.shutdownNow() }
    }

    companion object {
        private fun regionUuid(prefix: Long, regionIndex: Int, slot: Int): UUID {
            val hi = ((prefix and 0xFFFFFFFFL) shl 32) or ((regionIndex.toLong() and 0xFFFFL) shl 16) or 0x4000L
            val lo = (0x8000L shl 48) or (slot.toLong() and 0xFFFFFFFFFFFFL)
            return UUID(hi, lo)
        }

        private fun encodeSingleTextureEntry(textureId: UUID): ByteArray {
            val out = ByteArrayOutputStream(64)
            fun section(defaultBytes: ByteArray) {
                out.write(defaultBytes)
                out.write(0)
            }
            val oneFloat = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1f).array()
            val zeroS16 = byteArrayOf(0, 0)
            section(WireWriter().uuid(textureId).toByteArray())
            section(byteArrayOf(0, 0, 0, 0))
            section(oneFloat)
            section(oneFloat)
            section(zeroS16)
            section(zeroS16)
            section(zeroS16)
            section(byteArrayOf(0))
            section(byteArrayOf(0))
            section(byteArrayOf(0))
            return out.toByteArray()
        }

        private fun encodeFullObjectUpdate(
            localId: Long,
            fullId: UUID,
            pcode: Int,
            position: Vec3,
            scale: Vec3,
            textureEntry: ByteArray,
            meshAssetId: UUID?,
            pbrMaterialId: UUID?,
        ): ByteArray {
            val params = PrimParams()
            val motion = if (pcode == PCode.AVATAR) {
                WireWriter()
                    .f32(0f).f32(0f).f32(1f).f32(0f)
                    .vec3(position.x, position.y, position.z)
                    .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                    .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                    .toByteArray()
            } else {
                WireWriter()
                    .vec3(position.x, position.y, position.z)
                    .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                    .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
                    .toByteArray()
            }
            val extraBlocks = ArrayList<Pair<Int, ByteArray>>(2)
            if (meshAssetId != null) {
                extraBlocks += 0x30 to WireWriter().uuid(meshAssetId).u8(5).toByteArray()
            }
            if (pbrMaterialId != null) {
                extraBlocks += PARAMS_RENDER_MATERIAL to renderMaterialPayload(listOf(pbrMaterialId))
            }
            val extraParams = if (extraBlocks.isEmpty()) {
                byteArrayOf(0)
            } else {
                val ew = WireWriter().u8(extraBlocks.size)
                for ((type, payload) in extraBlocks) {
                    val _ = ew.u16(type).u32(payload.size.toLong()).bytes(payload)
                }
                ew.toByteArray()
            }
            val q = intArrayOf(
                (params.pathBegin / 0.00002f).roundToInt(),
                50000 - (params.pathEnd / 0.00002f).roundToInt(),
                200 - (params.pathScaleX / 0.01f).roundToInt(),
                200 - (params.pathScaleY / 0.01f).roundToInt(),
                0, 0, 0, 0, 0, 0, 0, 0, 0,
                (params.profileBegin / 0.00002f).roundToInt(),
                50000 - (params.profileEnd / 0.00002f).roundToInt(),
                (params.profileHollow / 0.00002f).roundToInt(),
            )
            val w = WireWriter().u64(0).u16(0).u8(1)
            val _ = w.u32(localId).u8(0).uuid(fullId).u32(0).u8(pcode).u8(0).u8(ClickAction.TOUCH)
                .vec3(scale.x, scale.y, scale.z).bin1(motion)
            val _ = w.u32(0L).u32(0L)
            val _ = w.u8(params.pathCurve).u8(params.profileCurve).u16(q[0]).u16(q[1]).u8(q[2]).u8(q[3])
            for (i in 4..12) {
                val _ = w.u8(q[i] and 0xFF)
            }
            val _ = w.u16(q[13]).u16(q[14]).u16(q[15])
            val _ = w.bin2(textureEntry).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
            val textRgba = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
            val _ = w.str1("").bytes(textRgba).str1("").bin1(ByteArray(0)).bin1(extraParams)
            val _ = w.uuid(FaceAppearance.NULL_ID).uuid(FaceAppearance.NULL_ID).f32(0f).u8(0).f32(0f)
                .u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
            return w.toByteArray()
        }

        private fun buildPyramidLlMesh(): ByteArray {
            val corners = listOf(-0.5f to -0.5f, 0.5f to -0.5f, 0.5f to 0.5f, -0.5f to 0.5f)
            val verts = ArrayList<Triple<Float, Float, Float>>()
            val tris = ArrayList<Int>()
            for (i in 0 until 4) {
                val a = corners[i]
                val b = corners[(i + 1) % 4]
                val base = verts.size
                verts += Triple(a.first, a.second, -0.5f)
                verts += Triple(b.first, b.second, -0.5f)
                verts += Triple(0f, 0f, 0.5f)
                tris += listOf(base, base + 1, base + 2)
            }
            val base = verts.size
            for (c in corners) verts += Triple(c.first, c.second, -0.5f)
            tris += listOf(base, base + 2, base + 1, base, base + 3, base + 2)
            fun q(v: Float) = ((v + 0.5f) * 65535f).roundToInt().coerceIn(0, 65535)
            val pos = ArrayList<Int>(verts.size * 3)
            for ((x, y, z) in verts) {
                pos += q(x)
                pos += q(y)
                pos += q(z)
            }
            val sub = BinaryLlsdBuilder()
                .arr(1).map(3)
                .key("Position").bin(u16LeBytes(pos))
                .key("TriangleList").bin(u16LeBytes(tris))
                .key("PositionDomain").map(2)
                .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
                .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
                .endMap().endMap().endArr().bytes()
            val deflater = Deflater()
            deflater.setInput(sub)
            deflater.finish()
            val comp = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                comp.write(buf, 0, deflater.deflate(buf))
            }
            deflater.end()
            val block = comp.toByteArray()
            val header = BinaryLlsdBuilder()
                .map(1)
                .key("high_lod").map(2)
                .key("offset").int(0)
                .key("size").int(block.size)
                .endMap().endMap().bytes()
            return header + block
        }

        private fun u16LeBytes(values: List<Int>): ByteArray {
            val out = ByteArray(values.size * 2)
            values.forEachIndexed { idx, v ->
                out[idx * 2] = (v and 0xFF).toByte()
                out[idx * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }

        private class BinaryLlsdBuilder {
            private val out = ByteArrayOutputStream()
            private fun be32(v: Int) {
                out.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
            }

            fun map(n: Int) = apply {
                out.write('{'.code)
                be32(n)
            }

            fun endMap() = apply { out.write('}'.code) }

            fun arr(n: Int) = apply {
                out.write('['.code)
                be32(n)
            }

            fun endArr() = apply { out.write(']'.code) }

            fun key(k: String) = apply {
                val b = k.toByteArray(Charsets.UTF_8)
                out.write('k'.code)
                be32(b.size)
                out.write(b)
            }

            fun int(v: Int) = apply {
                out.write('i'.code)
                be32(v)
            }

            fun real(v: Double) = apply {
                out.write('r'.code)
                val bits = java.lang.Double.doubleToRawLongBits(v)
                be32((bits ushr 32).toInt())
                be32(bits.toInt())
            }

            fun bin(b: ByteArray) = apply {
                out.write('b'.code)
                be32(b.size)
                out.write(b)
            }

            fun bytes(): ByteArray = out.toByteArray()
        }
    }
}
