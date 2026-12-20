package app.linkpoint.viewer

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
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.BitWriter
import app.linkpoint.core.terrain.TerrainDecoder
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Android-compatible in-process multi-region Second Life mock grid using plain [ServerSocket]
 * and [DatagramSocket] (no `com.sun.net.httpserver` dependency).
 *
 * Each simulated region advertises distinct deterministic texture and mesh asset UUIDs so every
 * teleport forces fresh HTTP download, native OpenJPEG decode, GPU upload, and cache eviction.
 */
internal class AndroidLoopbackMockGrid(
    regionCount: Int = 12,
    private val textureSizePx: Int = 128,
) : AutoCloseable {

    data class RegionSpec(
        val index: Int,
        val name: String,
        val gridX: Int,
        val gridY: Int,
        val textureIds: List<UUID>,
        val terrainDetailIds: List<UUID>,
        val meshIds: List<UUID>,
    ) {
        val regionHandle: Long
            get() = ((gridX.toLong() * 256L) shl 32) or (gridY.toLong() * 256L)
    }

    val agentId: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
    val sessionId: UUID = UUID.fromString("66666666-7777-8888-9999-000000000000")
    val circuitCode: Int = 424242
    val regions: List<RegionSpec> = List(regionCount.coerceAtLeast(2)) { idx ->
        RegionSpec(
            index = idx,
            name = if (idx == 0) "Mock Isle" else "Mock Region $idx",
            gridX = 1000 + idx,
            gridY = 1001,
            textureIds = List(6) { slot -> deterministicUuid(0xc0c0c0c0L, idx, slot + 1) },
            terrainDetailIds = List(4) { slot -> deterministicUuid(0xc1c1c1c1L, idx, slot + 1) },
            meshIds = List(2) { slot -> deterministicUuid(0xd0d0d0d0L, idx, slot + 1) },
        )
    }

    val textureRequests = CopyOnWriteArrayList<String>()
    val meshRequests = CopyOnWriteArrayList<String>()
    val teleportsCompleted = AtomicInteger(0)

    @Volatile
    var currentRegionIndex: Int = 0
        private set

    val currentRegion: RegionSpec get() = regions[currentRegionIndex]

    private lateinit var httpSocket: ServerSocket
    private lateinit var udpSocket: DatagramSocket
    private val httpExecutor = Executors.newCachedThreadPool()
    private val textureMeta = HashMap<UUID, Pair<Int, Int>>()
    private val textureCache = ConcurrentHashMap<UUID, ByteArray>()
    private val meshIds = HashSet<UUID>()
    private val eqPollsByRegion = ConcurrentHashMap<String, AtomicInteger>()
    private val cachedMeshPayload: ByteArray = buildPyramidMesh()

    @Volatile
    private var running = false

    @Volatile
    private var clientAddress: java.net.SocketAddress? = null
    private val seq = AtomicInteger(0)
    private val scenarioGeneration = AtomicInteger(0)

    val loginUrl: String get() = "http://127.0.0.1:${httpSocket.localPort}/login"

    init {
        for (region in regions) {
            region.textureIds.forEachIndexed { idx, id -> textureMeta[id] = region.index to (idx + 1) }
            region.terrainDetailIds.forEachIndexed { idx, id -> textureMeta[id] = region.index to (idx + 10) }
            meshIds.addAll(region.meshIds)
        }
    }

    fun start(): AndroidLoopbackMockGrid {
        running = true
        httpSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        udpSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
            soTimeout = 150
        }
        Thread(::httpAcceptLoop, "android-mockgrid-http").apply {
            isDaemon = true
            start()
        }
        Thread(::udpLoop, "android-mockgrid-udp").apply {
            isDaemon = true
            start()
        }
        return this
    }

    fun textureBytesFor(textureId: UUID): ByteArray {
        val (regionIndex, slot) = textureMeta[textureId] ?: (0 to 1)
        return textureCache.computeIfAbsent(textureId) {
            encodeProceduralJ2k(regionIndex = regionIndex, slot = slot, size = textureSizePx)
        }
    }

    private fun httpAcceptLoop() {
        while (running) {
            val socket = try {
                httpSocket.accept()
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
        socket.use { sock ->
            val _ = runCatching {
                sock.soTimeout = 10_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val rawTarget = parts[1]
                var contentLength = 0
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim()
                        if (name.equals("Content-Length", ignoreCase = true)) {
                            contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: 0
                        }
                    }
                }
                if (contentLength > 0) {
                    val discard = ByteArray(contentLength.coerceAtMost(1_048_576))
                    var read = 0
                    while (read < discard.size) {
                        val n = input.read(discard, read, discard.size - read)
                        if (n <= 0) break
                        read += n
                    }
                }

                val path = rawTarget.substringBefore('?')
                val query = rawTarget.substringAfter('?', "")
                val (status, contentType, body) = routeHttp(path, query)
                val out = sock.getOutputStream()
                val header = buildString {
                    append("HTTP/1.1 ").append(status).append(' ')
                        .append(if (status == 200) "OK" else "Not Found").append("\r\n")
                    append("Content-Type: ").append(contentType).append("\r\n")
                    append("Content-Length: ").append(body.size).append("\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                out.write(header)
                if (body.isNotEmpty()) out.write(body)
                out.flush()
            }
        }
    }

    private fun routeHttp(path: String, query: String): Triple<Int, String, ByteArray> {
        val base = "http://127.0.0.1:${httpSocket.localPort}"
        return when (path) {
            "/login" -> Triple(200, "text/xml", buildLoginXml(base).toByteArray(Charsets.UTF_8))

            "/seed" -> {
                val regionParam = query.substringAfter("region=", "").substringBefore('&')
                val eqSuffix = if (regionParam.isNotEmpty()) "?region=$regionParam" else ""
                val caps = mapOf(
                    "EventQueueGet" to "$base/eq$eqSuffix",
                    "GetTexture" to "$base/tex",
                    "GetMesh2" to "$base/mesh",
                    "ExtEnvironment" to "$base/env",
                )
                Triple(200, "application/llsd+xml", Llsd.toXml(caps).toByteArray(Charsets.UTF_8))
            }

            "/eq" -> {
                val regionKey = query.substringAfter("region=", "").substringBefore('&')
                val polls = eqPollsByRegion.computeIfAbsent(regionKey) { AtomicInteger(0) }
                val pollId = polls.incrementAndGet()
                if (pollId > 1) {
                    try {
                        Thread.sleep(2500)
                    } catch (_: InterruptedException) { }
                }
                Triple(
                    200,
                    "application/llsd+xml",
                    Llsd.toXml(mapOf("id" to pollId, "events" to emptyList<Any>())).toByteArray(Charsets.UTF_8),
                )
            }

            "/env" -> {
                val envBody = mapOf(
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
                Triple(200, "application/llsd+xml", Llsd.toXml(envBody).toByteArray(Charsets.UTF_8))
            }

            "/tex" -> {
                val id = query.substringAfter("texture_id=", "").substringBefore('&')
                textureRequests += id
                val uuid = runCatching { UUID.fromString(id) }.getOrNull()
                if (uuid != null && textureMeta.containsKey(uuid)) {
                    Triple(200, "image/x-j2c", textureBytesFor(uuid))
                } else {
                    Triple(404, "text/plain", ByteArray(0))
                }
            }

            "/mesh" -> {
                val id = query.substringAfter("mesh_id=", "").substringBefore('&')
                meshRequests += id
                val uuid = runCatching { UUID.fromString(id) }.getOrNull()
                if (uuid != null && uuid in meshIds) {
                    Triple(200, "application/vnd.ll.mesh", cachedMeshPayload)
                } else {
                    Triple(404, "text/plain", ByteArray(0))
                }
            }

            else -> Triple(404, "text/plain", ByteArray(0))
        }
    }

    private fun buildLoginXml(base: String): String = """<?xml version="1.0"?><methodResponse><params><param><value><struct>
        <member><name>login</name><value><string>true</string></value></member>
        <member><name>agent_id</name><value><string>$agentId</string></value></member>
        <member><name>session_id</name><value><string>$sessionId</string></value></member>
        <member><name>secure_session_id</name><value><string>${UUID.randomUUID()}</string></value></member>
        <member><name>circuit_code</name><value><i4>$circuitCode</i4></value></member>
        <member><name>sim_ip</name><value><string>127.0.0.1</string></value></member>
        <member><name>sim_port</name><value><i4>${udpSocket.localPort}</i4></value></member>
        <member><name>seed_capability</name><value><string>$base/seed?region=0</string></value></member>
        <member><name>first_name</name><value><string>Mock</string></value></member>
        <member><name>last_name</name><value><string>Resident</string></value></member>
        <member><name>region_x</name><value><i4>${regions[0].gridX * 256}</i4></value></member>
        <member><name>region_y</name><value><i4>${regions[0].gridY * 256}</i4></value></member>
        <member><name>message</name><value><string>Welcome to Android loopback mock grid</string></value></member>
        </struct></value></param></params></methodResponse>"""

    private fun udpLoop() {
        val buf = ByteArray(4096)
        while (running) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                udpSocket.receive(dp)
                val sender = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)), sender)
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        // Pin replies/scene streams to the destination socket that sent
                        // CompleteAgentMovement so delayed PacketAcks from the dying origin
                        // circuit cannot redirect RegionHandshake/scene to the closed socket.
                        clientAddress = sender
                        val region = currentRegion
                        val gen = scenarioGeneration.incrementAndGet()
                        Thread({ sendRegionScenario(region, gen, sender) }, "android-mockgrid-region-$gen").apply {
                            isDaemon = true
                            start()
                        }
                    }

                    Msg.AgentWearablesRequest -> send(
                        Outgoing(
                            Msg.AgentWearablesUpdate,
                            WireWriter().uuid(agentId).uuid(sessionId).u32(1).u8(0).toByteArray(),
                            reliable = true,
                        ),
                        sender,
                    )

                    Msg.MapNameRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val flags = r.u32()
                        r.u32()
                        r.bool()
                        val query = r.str1().trim()
                        val matched = regions.filter { query.isEmpty() || it.name.contains(query, ignoreCase = true) }
                        sendMapBlockReply(flags, matched, sender)
                    }

                    Msg.TeleportLocationRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val targetHandle = r.u64()
                        val target = regions.firstOrNull { it.regionHandle == targetHandle }
                        if (target != null) {
                            currentRegionIndex = target.index
                            scenarioGeneration.incrementAndGet()
                            teleportsCompleted.incrementAndGet()
                            sendTeleportTransition(target, sender)
                        }
                    }

                    Msg.StartPingCheck -> {
                        val pingId = WireReader(p.body).u8()
                        send(Messages.completePingCheck(pingId), sender)
                    }

                    Msg.LogoutRequest -> send(
                        Outgoing(
                            Msg.LogoutReply,
                            WireWriter().uuid(agentId).uuid(sessionId).u8(1).uuid(UUID(0, 0)).toByteArray(),
                            reliable = true,
                        ),
                        sender,
                    )
                }
            } catch (_: java.net.SocketTimeoutException) {
            } catch (_: IOException) {
                if (!running) return
            }
        }
    }

    private fun send(m: Outgoing, target: java.net.SocketAddress? = clientAddress) {
        val destination = target ?: return
        val encoded = PacketCodec.encode(seq.incrementAndGet(), if (m.reliable) PacketFlags.RELIABLE else 0, m.id, m.body)
        val _ = runCatching { udpSocket.send(DatagramPacket(encoded, encoded.size, destination)) }
    }

    private fun sendMapBlockReply(flags: Long, matched: List<RegionSpec>, target: java.net.SocketAddress) {
        val w = WireWriter().uuid(agentId).u32(flags)
        if (matched.isEmpty()) {
            w.u8(1).u16(0).u16(0).str1("").u8(255).u32(0).u8(0).u8(0).uuid(UUID(0, 0))
        } else {
            val capped = matched.take(255)
            w.u8(capped.size)
            for (region in capped) {
                w.u16(region.gridX).u16(region.gridY).str1(region.name)
                    .u8(13).u32(0).u8(20).u8(1).uuid(UUID(0, 0))
            }
        }
        send(Outgoing(Msg.MapBlockReply, w.toByteArray(), reliable = true), target)
    }

    private fun sendTeleportTransition(target: RegionSpec, targetAddress: java.net.SocketAddress) {
        val tpFlags = 16L
        send(Outgoing(Msg.TeleportStart, WireWriter().u32(tpFlags).toByteArray(), reliable = true), targetAddress)
        send(
            Outgoing(
                Msg.TeleportProgress,
                WireWriter().uuid(agentId).u32(tpFlags).str1("Teleporting to ${target.name}").toByteArray(),
                reliable = true,
            ),
            targetAddress,
        )
        val ipBytes = byteArrayOf(127, 0, 0, 1)
        val seedUrl = "http://127.0.0.1:${httpSocket.localPort}/seed?region=${target.index}"
        val finishBody = WireWriter()
            .uuid(agentId)
            .u32(0)
            .bytes(ipBytes)
            .u8((udpSocket.localPort ushr 8) and 0xFF)
            .u8(udpSocket.localPort and 0xFF)
            .u64(target.regionHandle)
            .str2(seedUrl)
            .u8(13)
            .u32(tpFlags)
            .toByteArray()
        send(Outgoing(Msg.TeleportFinish, finishBody, reliable = true), targetAddress)
    }

    private fun sendRegionScenario(region: RegionSpec, generation: Int, target: java.net.SocketAddress) {
        val groundZ = 25f
        send(
            Outgoing(
                Msg.AgentMovementComplete,
                WireWriter().uuid(agentId).uuid(sessionId)
                    .vec3(122f, 122f, groundZ + 1f)
                    .vec3(1f, 0f, 0f)
                    .u64(region.regionHandle)
                    .u32(0).u16(0)
                    .toByteArray(),
                reliable = true,
            ),
            target,
        )
        val handshake = WireWriter()
            .u32(0).u8(13).str1(region.name)
            .uuid(UUID(2, 2 + region.index.toLong())).bool(false)
            .f32(20f).f32(1f).uuid(UUID(3, 3 + region.index.toLong()))
        repeat(4) { handshake.uuid(UUID(0, 0)) }
        region.terrainDetailIds.forEach { handshake.uuid(it) }
        listOf(16f, 16f, 18f, 18f).forEach { handshake.f32(it) }
        listOf(24f, 24f, 24f, 24f).forEach { handshake.f32(it) }
        send(Outgoing(Msg.RegionHandshake, handshake.toByteArray(), reliable = true), target)

        if (generation != scenarioGeneration.get()) return

        // Send a flat terrain layer around the camera/avatar.
        val flatPatch = FloatArray(256) { groundZ }
        val patches = listOf(
            Triple(7, 7, flatPatch),
            Triple(8, 7, flatPatch),
            Triple(7, 8, flatPatch),
            Triple(8, 8, flatPatch),
        )
        send(
            Outgoing(
                Msg.LayerData,
                WireWriter().u8(0x4C).bin2(encodeTerrainLayer(patches)).toByteArray(),
                reliable = false,
            ),
            target,
        )

        // Send textured prims positioned directly in front of the avatar at (122, 122) looking +X/+Y.
        region.textureIds.forEachIndexed { idx, texId ->
            if (generation != scenarioGeneration.get()) return
            val x = 126f + (idx % 3) * 3f
            val y = 123f + (idx / 3) * 3f
            send(
                Outgoing(
                    Msg.ObjectUpdate,
                    encodePrimObjectUpdate(
                        localId = 100L + idx,
                        position = Vec3(x, y, groundZ + 1.5f),
                        scale = Vec3(2f, 2f, 2f),
                        textureId = texId,
                        meshId = null,
                    ),
                    reliable = false,
                ),
                target,
            )
        }

        // Send distinct mesh objects referencing this region's mesh IDs + textures.
        region.meshIds.forEachIndexed { idx, meshId ->
            if (generation != scenarioGeneration.get()) return
            send(
                Outgoing(
                    Msg.ObjectUpdate,
                    encodePrimObjectUpdate(
                        localId = 200L + idx,
                        position = Vec3(128f + idx * 3f, 120f, groundZ + 1.5f),
                        scale = Vec3(2.5f, 2.5f, 2.5f),
                        textureId = region.textureIds[idx % region.textureIds.size],
                        meshId = meshId,
                    ),
                    reliable = false,
                ),
                target,
            )
        }

        if (generation != scenarioGeneration.get()) return
        // Send own avatar object so the camera tracks the region cleanly.
        send(
            Outgoing(
                Msg.ObjectUpdate,
                encodeAvatarObjectUpdate(
                    localId = 40L,
                    fullId = agentId,
                    position = Vec3(122f, 122f, groundZ + 1f),
                ),
                reliable = false,
            ),
            target,
        )
    }

    override fun close() {
        running = false
        val _ = runCatching { udpSocket.close() }
        val _ = runCatching { httpSocket.close() }
        val _ = runCatching { httpExecutor.shutdownNow() }
    }

    companion object {
        private fun deterministicUuid(prefix: Long, regionIndex: Int, slot: Int): UUID {
            val msb = (prefix shl 32) or ((regionIndex.toLong() and 0xFFFFL) shl 16) or 0x4000L
            val lsb = (0x8000L shl 48) or (slot.toLong() and 0xFFFFFFFFFFFFL)
            return UUID(msb, lsb)
        }

        private fun readLine(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return out.toString("ISO-8859-1")
        }

        private fun encodeProceduralJ2k(regionIndex: Int, slot: Int, size: Int): ByteArray {
            val pixels = ByteArray(size * size * 4)
            val seedR = (regionIndex * 53 + slot * 37) and 0xFF
            val seedG = (regionIndex * 97 + slot * 71) and 0xFF
            val seedB = (regionIndex * 131 + slot * 19) and 0xFF
            var out = 0
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val checker = ((x / 8) xor (y / 8)) and 1
                    pixels[out++] = ((seedR + x * 2 + checker * 48) and 0xFF).toByte()
                    pixels[out++] = ((seedG + y * 2 + checker * 32) and 0xFF).toByte()
                    pixels[out++] = ((seedB + x + y) and 0xFF).toByte()
                    pixels[out++] = 0xFF.toByte()
                }
            }
            return J2kEncoder.encodeCodestream(
                pixels = pixels,
                width = size,
                height = size,
                components = 4,
            )
        }

        private fun encodeSimpleTextureEntry(textureId: UUID): ByteArray {
            val out = ByteArrayOutputStream()
            fun writeSection(defaultBytes: ByteArray) {
                out.write(defaultBytes)
                out.write(0)
            }
            val floatOne = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1f).array()
            val zero2 = byteArrayOf(0, 0)
            writeSection(WireWriter().uuid(textureId).toByteArray())
            writeSection(byteArrayOf(0, 0, 0, 0)) // white RGBA (inverted)
            writeSection(floatOne)
            writeSection(floatOne)
            writeSection(zero2)
            writeSection(zero2)
            writeSection(zero2)
            writeSection(byteArrayOf(0))
            writeSection(byteArrayOf(0))
            writeSection(byteArrayOf(0))
            return out.toByteArray()
        }

        private fun encodePrimObjectUpdate(
            localId: Long,
            position: Vec3,
            scale: Vec3,
            textureId: UUID,
            meshId: UUID?,
        ): ByteArray {
            val motion = WireWriter()
                .vec3(position.x, position.y, position.z)
                .vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f)
                .toByteArray()
            val params = PrimParams()
            val extra = if (meshId != null) {
                val payload = WireWriter().uuid(meshId).u8(5).toByteArray()
                WireWriter().u8(1).u16(0x30).u32(payload.size.toLong()).bytes(payload).toByteArray()
            } else {
                byteArrayOf(0)
            }
            val w = WireWriter().u64(0).u16(0).u8(1)
            w.u32(localId).u8(0).uuid(UUID(0x1234, localId)).u32(0).u8(PCode.PRIM).u8(0).u8(ClickAction.TOUCH)
                .vec3(scale.x, scale.y, scale.z).bin1(motion)
            w.u32(0L).u32(0)
            w.u8(params.pathCurve).u8(params.profileCurve)
                .u16(0).u16(0).u8(100).u8(100)
            repeat(9) { w.u8(0) }
            w.u16(0).u16(0).u16(0)
            w.bin2(encodeSimpleTextureEntry(textureId)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
            val textRgba = byteArrayOf(
                ((SimObject.DEFAULT_TEXT_COLOR ushr 16) and 0xFF).toByte(),
                ((SimObject.DEFAULT_TEXT_COLOR ushr 8) and 0xFF).toByte(),
                (SimObject.DEFAULT_TEXT_COLOR and 0xFF).toByte(),
                ((SimObject.DEFAULT_TEXT_COLOR ushr 24) and 0xFF).toByte(),
            )
            w.str1("").bytes(textRgba).str1("").bin1(ByteArray(0)).bin1(extra)
            w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
            return w.toByteArray()
        }

        private fun encodeAvatarObjectUpdate(
            localId: Long,
            fullId: UUID,
            position: Vec3,
        ): ByteArray {
            val motion = WireWriter()
                .f32(0f).f32(0f).f32(1f).f32(0f)
                .vec3(position.x, position.y, position.z)
                .vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f)
                .vec3(0f, 0f, 0f)
                .toByteArray()
            val w = WireWriter().u64(0).u16(0).u8(1)
            w.u32(localId).u8(0).uuid(fullId).u32(0).u8(PCode.AVATAR).u8(0).u8(ClickAction.TOUCH)
                .vec3(0.45f, 0.6f, 1.9f).bin1(motion)
            w.u32(0L).u32(0)
            w.u8(0x10).u8(1).u16(0).u16(0).u8(100).u8(100)
            repeat(9) { w.u8(0) }
            w.u16(0).u16(0).u16(0)
            w.bin2(ByteArray(0)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
            w.str1("").bytes(byteArrayOf(0, 0, 0, 0)).str1("").bin1(ByteArray(0)).bin1(byteArrayOf(0))
            w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
            return w.toByteArray()
        }

        private fun encodeTerrainLayer(patches: List<Triple<Int, Int, FloatArray>>): ByteArray {
            val quantize = FloatArray(256) { 1f / (1f + 2f * ((it % 16) + (it / 16))) }
            val cosines = FloatArray(256).also { t ->
                val h = (PI.toFloat() * 0.5f / 16f)
                for (u in 0 until 16) for (n in 0 until 16) t[u * 16 + n] = cos((2f * n + 1f) * u * h)
            }
            val ooSqrt2 = 0.7071067811865475f
            val w = BitWriter()
            w.bits(264, 16)
            w.bits(16, 8)
            w.bits(TerrainDecoder.LAYER_LAND, 8)
            for ((x, y, data) in patches) {
                val zmin = data.min()
                val zmax = data.max()
                val range = ((zmax - zmin) + 1f).toInt()
                val premult = (1f / range) * (1 shl 10)
                val sub = (1 shl 9).toFloat() + zmin * premult
                val block = FloatArray(256) { data[it] * premult - sub }
                val ftemp = FloatArray(256)
                for (line in 0 until 16) {
                    val ls = line * 16
                    var total = 0f
                    for (n in 0 until 16) total += block[ls + n]
                    ftemp[ls] = ooSqrt2 * total
                    for (u in 1 until 16) {
                        total = 0f
                        for (n in 0 until 16) total += block[ls + n] * cosines[u * 16 + n]
                        ftemp[ls + u] = total
                    }
                }
                val itemp = IntArray(256)
                val oosob = 2f / 16f
                for (col in 0 until 16) {
                    var total = 0f
                    for (n in 0 until 16) total += ftemp[16 * n + col]
                    itemp[TerrainDecoder.copyMatrix[col]] = (ooSqrt2 * total * oosob * quantize[col]).toInt()
                    for (u in 1 until 16) {
                        total = 0f
                        for (n in 0 until 16) total += ftemp[16 * n + col] * cosines[u * 16 + n]
                        itemp[TerrainDecoder.copyMatrix[16 * u + col]] = (total * oosob * quantize[16 * u + col]).toInt()
                    }
                }
                var wbits = 2
                for (v in itemp) {
                    var t = abs(v)
                    var b = 0
                    while (t > 0) {
                        b++
                        t = t shr 1
                    }
                    if (b + 1 > wbits) wbits = b + 1
                }
                w.bits((136 and 0xF0) or (wbits - 2), 8)
                w.float(zmin)
                w.bits(range, 16)
                w.bits((y and 0x1F) + (x shl 5), 10)
                for (i in 0 until 256) {
                    val t = itemp[i]
                    if (t == 0) {
                        if ((i until 256).all { itemp[it] == 0 }) {
                            w.bits(2, 2)
                            break
                        }
                        w.bits(0, 1)
                    } else {
                        w.bits(if (t < 0) 7 else 6, 3)
                        w.bits(abs(t), wbits)
                    }
                }
            }
            w.bits(97, 8)
            return w.toByteArray()
        }

        private fun buildPyramidMesh(): ByteArray {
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

            fun q(v: Float) = (((v + 0.5f) / 1.0f) * 65535f).roundToInt().coerceIn(0, 65535)
            val pos = ArrayList<Int>(verts.size * 3)
            for ((x, y, z) in verts) {
                pos += q(x)
                pos += q(y)
                pos += q(z)
            }
            fun u16s(values: List<Int>): ByteArray {
                val out = ByteArray(values.size * 2)
                for (i in values.indices) {
                    out[i * 2] = (values[i] and 0xFF).toByte()
                    out[i * 2 + 1] = ((values[i] ushr 8) and 0xFF).toByte()
                }
                return out
            }
            val sub = LlsdBinaryBuilder()
                .arr(1).map(3)
                .key("Position").bin(u16s(pos))
                .key("TriangleList").bin(u16s(tris))
                .key("PositionDomain").map(2)
                .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
                .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
                .endMap().endMap().endArr().bytes()
            val deflater = Deflater()
            deflater.setInput(sub)
            deflater.finish()
            val comp = ByteArrayOutputStream()
            val tmp = ByteArray(2048)
            while (!deflater.finished()) comp.write(tmp, 0, deflater.deflate(tmp))
            deflater.end()
            val block = comp.toByteArray()
            val header = LlsdBinaryBuilder()
                .map(1).key("high_lod").map(2)
                .key("offset").int(0)
                .key("size").int(block.size)
                .endMap().endMap().bytes()
            return header + block
        }

        private class LlsdBinaryBuilder {
            private val out = ByteArrayOutputStream()
            private fun be32(v: Int) = out.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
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
            fun key(s: String) = apply {
                val b = s.toByteArray(Charsets.UTF_8)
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
                for (i in 7 downTo 0) out.write(((bits ushr (i * 8)) and 0xFF).toInt())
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
