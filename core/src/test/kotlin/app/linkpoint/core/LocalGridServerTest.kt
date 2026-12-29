package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.XmlRpc
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportMessages
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarAnimations
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.sim.LocalGridOarCodec
import app.linkpoint.core.sim.LocalGridServer
import app.linkpoint.core.sim.LocalScenePrim
import app.linkpoint.core.sim.LocalSimPhysics
import app.linkpoint.core.terrain.TerrainDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ThreadPoolExecutor
import kotlin.math.abs
import kotlin.math.atan2

class LocalGridServerTest {
    @Test
    fun xmlRpcMethodCallsCanBeParsedAndAnswered() {
        val request = XmlRpc.methodCall("login_to_simulator", mapOf("first" to "Ada", "last" to "Resident"))
        val parsed = XmlRpc.parseMethodCall(request)
        assertEquals("login_to_simulator", parsed.method)
        assertEquals("Ada", (parsed.parameters.single() as Map<*, *>)["first"])
        val response = XmlRpc.parseResponse(XmlRpc.methodResponse(mapOf("login" to "true")))
        assertEquals("true", (response as Map<*, *>)["login"])
    }

    @Test
    fun localLoginCreatesStableResidentAndPersistsIt() = runBlocking {
        val directory = Files.createTempDirectory("linkpoint-local-grid").toFile()
        val storage = directory.resolve("residents.properties")
        val firstId = LocalGridServer(storage, "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
            server.start()
            val result = LoginClient.login(
                UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL),
                LoginRequest(
                    LoginClient.resolveCustomGrid(UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL), "http://127.0.0.1:${server.endpoint.httpPort}"),
                    "Ada Resident",
                    "local",
                    deviceId = "test-device",
                ),
            )
            assertEquals("Ada Resident", result.fullName)
            assertTrue(result.inventorySkeleton.isNotEmpty())
            assertEquals("127.0.0.1", result.simIp)
            assertEquals("Linkpoint Local", LoginClient.resolveCustomGrid(UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL), server.endpoint.loginUrl).label)
            assertNotEquals(0, result.simPort)
            result.agentId
        }

        LocalGridServer(storage, "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
            server.start()
            val result = LoginClient.login(
                UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL),
                LoginRequest(
                    Grid("local", "Local Region", server.endpoint.loginUrl),
                    "Ada Resident",
                    "local",
                    deviceId = "test-device",
                ),
            )
            assertEquals(firstId, result.agentId)
        }
        directory.deleteRecursively()
        Unit
    }

    @Test
    fun lanInviteCodeProtectsLoginAndUdpStreamsRegion() = runBlocking {
        val directory = Files.createTempDirectory("linkpoint-local-grid-lan").toFile()
        val server = LocalGridServer(
            directory.resolve("residents.properties"),
            "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            inviteCode = "73190428",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            try {
                LoginClient.login(http, LoginRequest(grid, "A Visitor", "wrong", deviceId = "test-device"))
                throw AssertionError("incorrect invite code should be refused")
            } catch (e: LoginFailure) {
                assertEquals("bad_credentials", e.code)
            }

            val result = LoginClient.login(http, LoginRequest(grid, "A Visitor", "73190428", deviceId = "test-device"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 250
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                val target = InetAddress.getByName(result.simIp)
                fun send(seq: Int, message: Outgoing, resent: Boolean = false) {
                    var flags = if (message.reliable) PacketFlags.RELIABLE else 0
                    if (resent) flags = flags or PacketFlags.RESENT
                    val bytes = PacketCodec.encode(
                        seq,
                        flags,
                        message.id,
                        message.body,
                    )
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                }
                val sessionId = java.util.UUID.fromString(result.sessionId)
                val agentId = java.util.UUID.fromString(result.agentId)
                send(1, Messages.useCircuitCode(result.circuitCode, sessionId, agentId))
                var circuitSentAt = System.currentTimeMillis()
                var movementSentAt = 0L
                send(2, Messages.completeAgentMovement(agentId, sessionId, result.circuitCode))
                movementSentAt = System.currentTimeMillis()
                val seen = HashSet<Int>()
                var decodedTerrain = false
                var decodedObjects = 0
                var circuitAcknowledged = false
                var movementAcknowledged = false
                val until = System.currentTimeMillis() + 8_000
                while (System.currentTimeMillis() < until && !(Msg.RegionHandshake in seen && decodedTerrain && decodedObjects > 0)) {
                    val now = System.currentTimeMillis()
                    if (!circuitAcknowledged && now - circuitSentAt >= 400) {
                        send(1, Messages.useCircuitCode(result.circuitCode, sessionId, agentId), resent = true)
                        circuitSentAt = now
                    }
                    if (circuitAcknowledged && (movementSentAt == 0L || (!movementAcknowledged && now - movementSentAt >= 500))) {
                        send(2, Messages.completeAgentMovement(agentId, sessionId, result.circuitCode), resent = movementSentAt != 0L)
                        movementSentAt = now
                    }
                    val buffer = ByteArray(65_507)
                    val response = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(response)
                        val packet = PacketCodec.decode(buffer, response.length)
                        seen += packet.messageId
                        if (packet.messageId == Msg.PacketAck) {
                            val reader = WireReader(packet.body)
                            repeat(reader.u8()) {
                                when (reader.u32().toInt()) {
                                    1 -> circuitAcknowledged = true
                                    2 -> movementAcknowledged = true
                                }
                            }
                        }
                        if (packet.messageId == Msg.LayerData) {
                            val reader = WireReader(packet.body)
                            reader.u8()
                            val terrain = TerrainDecoder.decode(reader.bin2())
                            decodedTerrain = terrain.patches.any { patch -> patch.heights.any { it in 23.9f..24.1f } }
                        }
                        if (packet.messageId == Msg.ObjectUpdate) {
                            decodedObjects += ObjectDecoder.decode(packet.messageId, packet.body)
                                .count { it is ObjectChange.Full }
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Continue until the bounded deadline so packets may arrive out of order.
                    }
                }
                assertTrue("RegionHandshake missing; seen=${seen.map { it.toString(16) }} circuit=$circuitAcknowledged movement=$movementAcknowledged", Msg.RegionHandshake in seen)
                assertTrue("Terrain patch missing; seen=${seen.map { it.toString(16) }}", decodedTerrain)
                assertTrue("Object updates missing; seen=${seen.map { it.toString(16) }}", decodedObjects > 0)
            }
        } finally {
            server.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun agentUpdateAlignsHeadAndCameraWithBodyYawAndLocalGridMovesAlongHeading() = runBlocking {
        val yawNorth = (kotlin.math.PI / 2.0).toFloat()
        val agentId = java.util.UUID.randomUUID()
        val sessionId = java.util.UUID.randomUUID()
        val packet = Messages.agentUpdate(
            agentId = agentId,
            sessionId = sessionId,
            cameraX = 128f,
            cameraY = 128f,
            cameraZ = 25f,
            controlFlags = app.linkpoint.core.net.AgentControl.AT_POS,
            bodyYaw = yawNorth,
        )
        val reader = WireReader(packet.body)
        reader.uuid()
        reader.uuid()
        val bodyRot = reader.vec3()
        val headRot = reader.vec3()
        reader.u8()
        reader.vec3() // camera center
        val camAt = reader.vec3()
        val camLeft = reader.vec3()
        assertEquals(kotlin.math.sin(yawNorth / 2f), bodyRot[2], 1e-4f)
        assertEquals(bodyRot[2], headRot[2], 1e-4f)
        assertEquals(0f, camAt[0], 1e-4f)
        assertEquals(1f, camAt[1], 1e-4f)
        assertEquals(-1f, camLeft[0], 1e-4f)
        assertEquals(0f, camLeft[1], 1e-4f)

        val directory = Files.createTempDirectory("linkpoint-local-grid-move").toFile()
        val server = LocalGridServer(directory.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "Walker Resident", "local", deviceId = "test-device"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 300
                val target = InetAddress.getByName(result.simIp)
                val sid = java.util.UUID.fromString(result.sessionId)
                val aid = java.util.UUID.fromString(result.agentId)
                var seq = 1
                fun sendMsg(message: Outgoing) {
                    val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                    val bytes = PacketCodec.encode(seq++, flags, message.id, message.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                }
                sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                // Drain initial avatar spawn at (128, 128, 25)
                var avatarObj: app.linkpoint.core.scene.SimObject? = null
                val initDeadline = System.currentTimeMillis() + 3_000
                val buf = ByteArray(65_507)
                while (System.currentTimeMillis() < initDeadline && avatarObj == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            avatarObj = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .map { it.obj }
                                .firstOrNull { it.fullId == aid }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Initial avatar update missing", avatarObj != null)

                // Face North (+Y) and move forward + fly up
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = app.linkpoint.core.net.AgentControl.AT_POS or
                            app.linkpoint.core.net.AgentControl.UP_POS or
                            app.linkpoint.core.net.AgentControl.FLY,
                        bodyYaw = yawNorth,
                    ),
                )

                var movedObj: app.linkpoint.core.scene.SimObject? = null
                val moveDeadline = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < moveDeadline && movedObj == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            movedObj = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .map { it.obj }
                                .firstOrNull { it.fullId == aid && it.position.y > 128.1f }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Avatar should advance along North (+Y) when facing yaw=pi/2", movedObj != null)
                assertEquals(128f, movedObj!!.position.x, 0.05f)
                assertTrue("Avatar Y should increase when walking North", movedObj.position.y > 128.2f)
                assertTrue("Avatar Z should increase when flying up", movedObj.position.z > LocalGridServer.TERRAIN_HEIGHT + 1.1f)
                assertEquals(kotlin.math.sin(yawNorth / 2f), movedObj.rotation.z, 0.02f)
            }
        } finally {
            server.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun residentIdsAreRandomlyGeneratedAndLegacyTwoFieldEntriesLoad() = runBlocking {
        val directory = Files.createTempDirectory("linkpoint-local-grid-uuids").toFile()
        val storage = directory.resolve("residents.properties")
        val predictedId = java.util.UUID.nameUUIDFromBytes("linkpoint-local:ada resident".toByteArray(Charsets.UTF_8)).toString()
        val predictedRoot = java.util.UUID.nameUUIDFromBytes("linkpoint-inventory:ada resident".toByteArray(Charsets.UTF_8)).toString()
        try {
            val (firstId, firstRoot) = LocalGridServer(storage, "127.0.0.1", httpPort = 0, udpPort = 0, inviteCode = "secret1234567890").use { server ->
                server.start()
                val result = LoginClient.login(
                    UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL),
                    LoginRequest(Grid("local", "Local Region", server.endpoint.loginUrl), "Ada Resident", "secret1234567890", deviceId = "test-device"),
                )
                assertNotEquals("Resident ID must not be deterministic", predictedId, result.agentId)
                assertNotEquals("Inventory root must not be deterministic", predictedRoot, result.inventoryRootId)
                result.agentId to result.inventoryRootId
            }

            LocalGridServer(storage, "127.0.0.1", httpPort = 0, udpPort = 0, inviteCode = "secret1234567890").use { server ->
                server.start()
                val result = LoginClient.login(
                    UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL),
                    LoginRequest(Grid("local", "Local Region", server.endpoint.loginUrl), "Ada Resident", "secret1234567890", deviceId = "test-device"),
                )
                assertEquals(firstId, result.agentId)
                assertEquals(firstRoot, result.inventoryRootId)
            }

            // Legacy 2-field properties entry still loads and receives a non-deterministic UUID.
            val legacyStorage = directory.resolve("legacy.properties")
            legacyStorage.writeText("legacy\\ resident=Legacy Resident\n")
            LocalGridServer(legacyStorage, "127.0.0.1", httpPort = 0, udpPort = 0).use { server ->
                server.start()
                val result = LoginClient.login(
                    UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL),
                    LoginRequest(Grid("local", "Local Region", server.endpoint.loginUrl), "Legacy Resident", "local", deviceId = "test-device"),
                )
                val legacyPredicted = java.util.UUID.nameUUIDFromBytes("linkpoint-local:legacy resident".toByteArray(Charsets.UTF_8)).toString()
                assertNotEquals(legacyPredicted, result.agentId)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun socketsBindToExplicitInterfaceAndNeverWildcard() {
        val directory = Files.createTempDirectory("linkpoint-local-grid-bind").toFile()
        try {
            LocalGridServer(
                directory.resolve("residents.properties"),
                advertisedHost = "127.0.0.1",
                httpPort = 0,
                udpPort = 0,
                bindAddress = "127.0.0.1",
                inviteCode = "0123456789abcdef",
            ).use { server ->
                server.start()
                val httpField = LocalGridServer::class.java.getDeclaredField("http").apply { isAccessible = true }
                val udpField = LocalGridServer::class.java.getDeclaredField("udp").apply { isAccessible = true }
                val httpSocket = httpField.get(server) as java.net.ServerSocket
                val udpSocket = udpField.get(server) as DatagramSocket
                assertTrue("HTTP socket must not bind 0.0.0.0", !httpSocket.inetAddress.isAnyLocalAddress)
                assertTrue("UDP socket must not bind 0.0.0.0", !udpSocket.localAddress.isAnyLocalAddress)
                assertEquals("127.0.0.1", httpSocket.inetAddress.hostAddress)
                assertEquals("127.0.0.1", udpSocket.localAddress.hostAddress)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun udpAuthRejectsForgedPacketsPreservesMovedPositionAndSurvivesTruncatedPayloads() = runBlocking {
        val directory = Files.createTempDirectory("linkpoint-local-grid-udp-auth").toFile()
        val server = LocalGridServer(
            directory.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
            inviteCode = "AbCdEf0123456789",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            // Wrong invite code on loopback is rejected.
            try {
                LoginClient.login(http, LoginRequest(grid, "Ada Resident", "inert-wrong-code-marker", deviceId = "test-device"))
                throw AssertionError("invalid credential must be rejected")
            } catch (e: LoginFailure) {
                assertEquals("bad_credentials", e.code)
            }

            val result = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "AbCdEf0123456789", deviceId = "test-device"))
            val aid = java.util.UUID.fromString(result.agentId)
            val sid = java.util.UUID.fromString(result.sessionId)
            val target = InetAddress.getByName(result.simIp)

            DatagramSocket().use { authed ->
                DatagramSocket().use { unauth ->
                    authed.soTimeout = 100
                    unauth.soTimeout = 100
                    var seq = 1
                    fun send(sock: DatagramSocket, message: Outgoing) {
                        val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                        val bytes = PacketCodec.encode(seq++, flags, message.id, message.body)
                        sock.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                    }
                    fun sendRaw(sock: DatagramSocket, msgId: Int, body: ByteArray) {
                        val bytes = PacketCodec.encode(seq++, PacketFlags.RELIABLE, msgId, body)
                        sock.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                    }

                    // Establish legitimate session and move North (+Y).
                    send(authed, Messages.useCircuitCode(result.circuitCode, sid, aid))
                    send(authed, Messages.completeAgentMovement(aid, sid, result.circuitCode))
                    val buf = ByteArray(65_507)
                    val yawNorth = (kotlin.math.PI / 2.0).toFloat()
                    var spawned = false
                    val spawnDeadline = System.currentTimeMillis() + 3_000
                    while (System.currentTimeMillis() < spawnDeadline && !spawned) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            authed.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                spawned = ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .any { it.obj.fullId == aid }
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Legitimate avatar should spawn", spawned)

                    send(
                        authed,
                        Messages.agentUpdate(
                            agentId = aid,
                            sessionId = sid,
                            cameraX = 128f,
                            cameraY = 128f,
                            cameraZ = 25f,
                            controlFlags = app.linkpoint.core.net.AgentControl.AT_POS,
                            bodyYaw = yawNorth,
                        ),
                    )
                    var movedY = 128f
                    val moveDeadline = System.currentTimeMillis() + 3_000
                    while (System.currentTimeMillis() < moveDeadline && movedY <= 128.25f) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            authed.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                val obj = ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .map { it.obj }
                                    .firstOrNull { it.fullId == aid }
                                if (obj != null) movedY = obj.position.y
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Avatar should have moved North", movedY > 128.2f)

                    // Stop walking so fixed-rate physics ticks settle before draining packets.
                    send(
                        authed,
                        Messages.agentUpdate(
                            agentId = aid,
                            sessionId = sid,
                            cameraX = 128f,
                            cameraY = movedY,
                            cameraZ = 25f,
                            controlFlags = 0L,
                            bodyYaw = yawNorth,
                        ),
                    )
                    kotlinx.coroutines.delay(150)

                    // Drain any remaining initial packets before testing forged packets.
                    while (true) {
                        try {
                            authed.receive(DatagramPacket(buf, buf.size))
                        } catch (_: java.net.SocketTimeoutException) {
                            break
                        }
                    }

                    // 1. Forged packets from unauthenticated socket must be dropped.
                    val zeroUuid = java.util.UUID(0L, 0L)
                    send(unauth, Messages.completeAgentMovement(aid, zeroUuid, 0))
                    send(unauth, Messages.completeAgentMovement(aid, sid, result.circuitCode))
                    send(unauth, Messages.chatFromViewer(zeroUuid, zeroUuid, "inert-udp-session-bypass-marker", 1, 0))
                    send(unauth, Messages.chatFromViewer(aid, zeroUuid, "inert-udp-session-bypass-marker", 1, 0))
                    send(unauth, Messages.chatFromViewer(aid, sid, "inert-udp-session-bypass-marker", 1, 0))
                    send(unauth, Messages.agentUpdate(aid, sid, controlFlags = app.linkpoint.core.net.AgentControl.AT_NEG))
                    send(unauth, Messages.logoutRequest(aid, zeroUuid))
                    send(unauth, Messages.logoutRequest(aid, sid))

                    // 2. Forged packets from authenticated socket with wrong session must also be dropped.
                    send(authed, Messages.chatFromViewer(aid, zeroUuid, "wrong-session-chat", 1, 0))
                    send(authed, Messages.logoutRequest(aid, zeroUuid))

                    // 3. Truncated UDP payloads must not crash serveUdp.
                    sendRaw(unauth, Msg.UseCircuitCode, byteArrayOf(1))
                    sendRaw(authed, Msg.CompleteAgentMovement, byteArrayOf(1, 2, 3))
                    sendRaw(authed, Msg.ChatFromViewer, byteArrayOf(1, 2, 3))
                    sendRaw(authed, Msg.AgentUpdate, byteArrayOf(1, 2, 3))
                    sendRaw(authed, Msg.LogoutRequest, byteArrayOf(1, 2, 3))

                    // Neither unauth nor authed should receive chat, logout, or position reset from forged packets.
                    var unauthReceived = false
                    try {
                        unauth.receive(DatagramPacket(buf, buf.size))
                        unauthReceived = true
                    } catch (_: java.net.SocketTimeoutException) { }
                    assertTrue("Unauthenticated socket must receive no UDP replies", !unauthReceived)

                    var forgedChatOrLogout = false
                    while (true) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            authed.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ChatFromSimulator || p.messageId == Msg.LogoutReply) {
                                forgedChatOrLogout = true
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            break
                        }
                    }
                    assertTrue("Forged chat or logout must not be processed", !forgedChatOrLogout)

                    // 4. Resent valid CompleteAgentMovement must NOT reset the moved avatar back to 128f.
                    send(authed, Messages.completeAgentMovement(aid, sid, result.circuitCode))
                    var resentY = -1f
                    val resentDeadline = System.currentTimeMillis() + 3_000
                    while (System.currentTimeMillis() < resentDeadline && resentY < 0f) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            authed.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                val obj = ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .map { it.obj }
                                    .firstOrNull { it.fullId == aid }
                                if (obj != null) resentY = obj.position.y
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Resent CompleteAgentMovement must keep moved position (was $resentY)", resentY > 128.2f)

                    // 5. Server UDP loop is still alive after truncated payloads: valid chat succeeds.
                    send(authed, Messages.chatFromViewer(aid, sid, "legit-chat-after-truncated", 1, 0))
                    var receivedValidChat = false
                    val chatDeadline = System.currentTimeMillis() + 3_000
                    while (System.currentTimeMillis() < chatDeadline && !receivedValidChat) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            authed.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ChatFromSimulator) {
                                val r = WireReader(p.body)
                                r.str1()
                                r.uuid()
                                r.uuid()
                                r.u8()
                                r.u8()
                                r.u8()
                                r.vec3()
                                if (r.str2() == "legit-chat-after-truncated") receivedValidChat = true
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Valid chat should succeed after truncated payloads", receivedValidChat)
                }
            }
        } finally {
            server.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun repeatLoginEvictsPreviousPeerAndCapabilityToken() = runBlocking {
        val directory = Files.createTempDirectory("linkpoint-local-grid-evict").toFile()
        val server = LocalGridServer(
            directory.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val first = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "test-device"))
            val firstCapResp = http.post(first.seedCapability, "<llsd><array/></llsd>".toByteArray(), "application/llsd+xml")
            assertEquals(200, firstCapResp.status)

            val second = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "test-device"))
            val evictedCapResp = http.post(first.seedCapability, "<llsd><array/></llsd>".toByteArray(), "application/llsd+xml")
            assertEquals("Old capability token must be evicted on repeat login", 403, evictedCapResp.status)

            val secondCapResp = http.post(second.seedCapability, "<llsd><array/></llsd>".toByteArray(), "application/llsd+xml")
            assertEquals(200, secondCapResp.status)
        } finally {
            server.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun spawnPointIsClearOfAllSceneObjects() {
        val intersects = LocalSimPhysics.intersectsAnyCollider(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = LocalGridServer.SPAWN_Z,
            colliders = LocalGridServer.SCENE_COLLIDERS,
        )
        org.junit.Assert.assertFalse("Default spawn point must not intersect any SCENE_OBJECTS collider", intersects)
    }

    @Test
    fun primCollisionStopsAndSlidesAlongFace() {
        val colliders = LocalGridServer.SCENE_COLLIDERS
        // Prim 2 is at (134, 128, 25.5) with size (2, 2, 3), so minX = 133.0.
        // Walk directly East (+X) from spawn (128, 128, 25) for 4 seconds (80 ticks).
        var state = LocalSimPhysics.AvatarPhysicsState(x = LocalGridServer.SPAWN_X, y = LocalGridServer.SPAWN_Y, z = LocalGridServer.SPAWN_Z, yaw = 0f)
        val walkEast = LocalSimPhysics.AvatarControlInput(controlFlags = app.linkpoint.core.net.AgentControl.AT_POS)
        repeat(80) {
            state = LocalSimPhysics.step(state, walkEast, colliders, LocalGridServer.TERRAIN_HEIGHT)
        }
        val expectedStopX = 133f - LocalSimPhysics.AVATAR_RADIUS
        assertEquals(expectedStopX, state.x, 0.02f)
        assertEquals(128f, state.y, 0.02f)
        assertEquals(0f, state.vx, 1e-4f)
        org.junit.Assert.assertFalse(
            "Avatar must remain outside all prim AABBs after walking into prim",
            LocalSimPhysics.intersectsAnyCollider(state.x, state.y, state.z, state.halfHeight, colliders),
        )

        // Now walk diagonally East + North (AT_POS + LEFT_POS while facing East) into the West face of Prim 2:
        // X must stay blocked at expectedStopX while Y slides North smoothly!
        val startY = state.y
        val diagInput = LocalSimPhysics.AvatarControlInput(
            controlFlags = app.linkpoint.core.net.AgentControl.AT_POS or app.linkpoint.core.net.AgentControl.LEFT_POS,
        )
        repeat(10) {
            state = LocalSimPhysics.step(state, diagInput, colliders, LocalGridServer.TERRAIN_HEIGHT)
        }
        assertEquals(expectedStopX, state.x, 0.02f)
        assertTrue("Avatar should slide along +Y while blocked on +X", state.y > startY + 0.5f)
        assertTrue("Sliding velocity vy should be positive", state.vy > 0.5f)
    }

    @Test
    fun gravityDescendsSmoothlyWhenFlyTurnsOffMidAir() {
        val startZ = LocalGridServer.TERRAIN_HEIGHT + 11f
        var state = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = startZ,
            flying = true,
            grounded = false,
        )
        val noInput = LocalSimPhysics.AvatarControlInput(controlFlags = 0L)
        // First tick after FLY turns off must NOT snap straight to TERRAIN_HEIGHT + 1f.
        state = LocalSimPhysics.step(state, noInput, LocalGridServer.SCENE_COLLIDERS, LocalGridServer.TERRAIN_HEIGHT)
        assertTrue("First tick after unfly should descend smoothly, not teleport to terrain", state.z > LocalGridServer.SPAWN_Z + 9f)
        assertTrue("Downward velocity should be negative under gravity", state.vz < 0f)
        org.junit.Assert.assertFalse(state.grounded)

        // Advance up to 60 ticks (3 seconds) — avatar should land smoothly on TERRAIN_HEIGHT + 1f.
        var prevZ = state.z
        var sawIntermediate = false
        repeat(60) {
            state = LocalSimPhysics.step(state, noInput, LocalGridServer.SCENE_COLLIDERS, LocalGridServer.TERRAIN_HEIGHT)
            if (!state.grounded && state.z < prevZ && state.z > LocalGridServer.SPAWN_Z) {
                sawIntermediate = true
            }
            prevZ = state.z
        }
        assertTrue("Expected smooth intermediate fall positions", sawIntermediate)
        assertTrue("Avatar should be grounded after falling", state.grounded)
        assertEquals(LocalGridServer.SPAWN_Z, state.z, 1e-4f)
        assertEquals(0f, state.vz, 1e-4f)
    }

    @Test
    fun groundJumpCrouchAndTurnRateIntegrateOverDt() {
        val colliders = LocalGridServer.SCENE_COLLIDERS
        var state = LocalSimPhysics.AvatarPhysicsState(x = LocalGridServer.SPAWN_X, y = LocalGridServer.SPAWN_Y, z = LocalGridServer.SPAWN_Z)

        // Jump (UP_POS) launches upward and lands back on terrain under gravity.
        state = LocalSimPhysics.step(state, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.UP_POS), colliders, LocalGridServer.TERRAIN_HEIGHT)
        assertTrue("Jump must increase Z above standing height", state.z > LocalGridServer.SPAWN_Z + 0.1f)
        assertTrue("Jump must impart positive vertical velocity", state.vz > 0f)
        org.junit.Assert.assertFalse(state.grounded)

        repeat(40) {
            state = LocalSimPhysics.step(state, LocalSimPhysics.AvatarControlInput(0L), colliders, LocalGridServer.TERRAIN_HEIGHT)
        }
        assertTrue("Avatar should land after jump", state.grounded)
        assertEquals(LocalGridServer.SPAWN_Z, state.z, 1e-4f)

        // Crouch (UP_NEG) lowers avatar Z and slows walk speed; releasing restores standing height.
        state = LocalSimPhysics.step(state, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.UP_NEG), colliders, LocalGridServer.TERRAIN_HEIGHT)
        assertTrue("Avatar should be crouching", state.crouching)
        assertEquals(LocalGridServer.TERRAIN_HEIGHT + LocalSimPhysics.CROUCH_HALF_HEIGHT, state.z, 1e-4f)

        state = LocalSimPhysics.step(state, LocalSimPhysics.AvatarControlInput(0L), colliders, LocalGridServer.TERRAIN_HEIGHT)
        org.junit.Assert.assertFalse("Releasing UP_NEG should exit crouch", state.crouching)
        assertEquals(LocalGridServer.SPAWN_Z, state.z, 1e-4f)

        // Turn left (TURN_LEFT) and turn right (YAW_NEG) integrate yaw at TURN_RATE_RAD_PER_SEC * dt.
        val initialYaw = state.yaw
        repeat(10) {
            state = LocalSimPhysics.step(state, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.TURN_LEFT), colliders, LocalGridServer.TERRAIN_HEIGHT)
        }
        val expectedLeftYaw = Messages.wrapAngle(initialYaw + LocalSimPhysics.TURN_RATE_RAD_PER_SEC * 10 * LocalSimPhysics.FIXED_DT)
        assertEquals(expectedLeftYaw, state.yaw, 1e-3f)
        assertEquals(LocalSimPhysics.TURN_RATE_RAD_PER_SEC, state.angularVelZ, 1e-4f)

        repeat(10) {
            state = LocalSimPhysics.step(state, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.YAW_NEG), colliders, LocalGridServer.TERRAIN_HEIGHT)
        }
        assertEquals(initialYaw, state.yaw, 1e-3f)
    }

    @Test
    fun sitOnPrimSitOnGroundAndStandUpUpdatePoseAndLockLocomotion() {
        val colliders = LocalGridServer.SCENE_COLLIDERS
        val start = LocalSimPhysics.AvatarPhysicsState(x = LocalGridServer.SPAWN_X, y = LocalGridServer.SPAWN_Y, z = LocalGridServer.SPAWN_Z)

        // Sit on Prim 2 (height 3m, center (134, 128, 25.5), maxZ 27.0).
        val prim2 = colliders.first { it.localId == 2L }
        val seated = LocalSimPhysics.sitOnPrim(start, prim2)
        assertEquals(2L, seated.seatedOnLocalId)
        assertTrue(seated.isSeated)
        assertEquals(0f, seated.vx, 1e-4f)
        assertEquals(2.0f, LocalSimPhysics.defaultSitOffsetZ(prim2), 1e-4f)
        assertEquals(0f, seated.sitLocalX, 1e-4f)
        assertEquals(0f, seated.sitLocalY, 1e-4f)
        assertEquals(2.0f, seated.sitLocalZ, 1e-4f)
        assertEquals(prim2.x, seated.x, 1e-4f)
        assertEquals(prim2.y, seated.y, 1e-4f)
        assertEquals(prim2.z + 2.0f, seated.z, 1e-4f)
        assertEquals(prim2.maxZ, seated.supportHeight, 1e-4f)

        // Custom non-zero sit offsets are preserved in both sitLocal and world coordinates.
        val customSeated = LocalSimPhysics.sitOnPrim(start, prim2, offsetX = 0.25f, offsetY = -0.5f, offsetZ = 1.25f)
        assertEquals(0.25f, customSeated.sitLocalX, 1e-4f)
        assertEquals(-0.5f, customSeated.sitLocalY, 1e-4f)
        assertEquals(1.25f, customSeated.sitLocalZ, 1e-4f)
        assertEquals(prim2.x + 0.25f, customSeated.x, 1e-4f)
        assertEquals(prim2.y - 0.5f, customSeated.y, 1e-4f)
        assertEquals(prim2.z + 1.25f, customSeated.z, 1e-4f)
        assertEquals(prim2.maxZ, customSeated.supportHeight, 1e-4f)

        // Movement controls must be ignored while seated.
        val afterWalk = LocalSimPhysics.step(
            seated,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.AT_POS or app.linkpoint.core.net.AgentControl.FLY),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        assertEquals(seated.x, afterWalk.x, 1e-4f)
        assertEquals(seated.y, afterWalk.y, 1e-4f)
        assertEquals(seated.z, afterWalk.z, 1e-4f)
        assertEquals(seated.sitLocalZ, afterWalk.sitLocalZ, 1e-4f)
        assertEquals(2L, afterWalk.seatedOnLocalId)

        // STAND_UP restores standing coordinates, clears sit-local offsets, and sets parentId = 0.
        val stood = LocalSimPhysics.step(afterWalk, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP), colliders, LocalGridServer.TERRAIN_HEIGHT)
        assertEquals(0L, stood.seatedOnLocalId)
        org.junit.Assert.assertFalse(stood.isSeated)
        assertEquals(LocalGridServer.SPAWN_X, stood.x, 1e-4f)
        assertEquals(LocalGridServer.SPAWN_Y, stood.y, 1e-4f)
        assertEquals(LocalGridServer.SPAWN_Z, stood.z, 1e-4f)
        assertEquals(0f, stood.sitLocalX, 1e-4f)
        assertEquals(0f, stood.sitLocalY, 1e-4f)
        assertEquals(0f, stood.sitLocalZ, 1e-4f)
        assertEquals(LocalGridServer.TERRAIN_HEIGHT, stood.supportHeight, 1e-4f)

        // SIT_ON_GROUND enters ground-sit, locks movement, and STAND_UP restores standing Z.
        val groundSat = LocalSimPhysics.step(stood, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.SIT_ON_GROUND), colliders, LocalGridServer.TERRAIN_HEIGHT)
        assertTrue(groundSat.sittingOnGround)
        assertEquals(0L, groundSat.seatedOnLocalId)
        assertEquals(LocalGridServer.TERRAIN_HEIGHT + LocalSimPhysics.SIT_GROUND_HALF_HEIGHT, groundSat.z, 1e-4f)

        val afterGroundWalk = LocalSimPhysics.step(groundSat, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.AT_POS), colliders, LocalGridServer.TERRAIN_HEIGHT)
        assertEquals(groundSat.x, afterGroundWalk.x, 1e-4f)

        val stoodFromGround = LocalSimPhysics.step(afterGroundWalk, LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP), colliders, LocalGridServer.TERRAIN_HEIGHT)
        org.junit.Assert.assertFalse(stoodFromGround.isSeated)
        assertEquals(LocalGridServer.SPAWN_Z, stoodFromGround.z, 1e-4f)
        assertTrue(stoodFromGround.grounded)

        // Elevated prim ground sit and stand up use prim top support height (West Platform, localId = 3, top = 26m).
        val platform = colliders.first { it.localId == 3L }
        val onPlatform = LocalSimPhysics.AvatarPhysicsState(
            x = platform.x,
            y = platform.y,
            z = platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT,
            grounded = true,
        )
        val platformGroundSat = LocalSimPhysics.step(
            onPlatform,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.SIT_ON_GROUND),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        assertTrue(platformGroundSat.sittingOnGround)
        assertTrue(platformGroundSat.grounded)
        assertEquals(platform.maxZ + LocalSimPhysics.SIT_GROUND_HALF_HEIGHT, platformGroundSat.z, 1e-4f)
        assertEquals(platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT, platformGroundSat.standZ, 1e-4f)
        assertEquals(platform.maxZ, platformGroundSat.supportHeight, 1e-4f)

        val platformStood = LocalSimPhysics.step(
            platformGroundSat,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        org.junit.Assert.assertFalse(platformStood.isSeated)
        assertTrue(platformStood.grounded)
        assertEquals(platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT, platformStood.z, 1e-4f)
        assertEquals(platform.maxZ, platformStood.supportHeight, 1e-4f)

        // Switching directly from ground sit on an elevated prim to sitting on another prim preserves standZ.
        val primFromGroundSit = LocalSimPhysics.sitOnPrim(platformGroundSat, prim2)
        assertEquals(prim2.localId, primFromGroundSit.seatedOnLocalId)
        assertEquals(platform.x, primFromGroundSit.standX, 1e-4f)
        assertEquals(platform.y, primFromGroundSit.standY, 1e-4f)
        assertEquals(platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT, primFromGroundSit.standZ, 1e-4f)
        val stoodBackToPlatform = LocalSimPhysics.step(
            primFromGroundSit,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        org.junit.Assert.assertFalse(stoodBackToPlatform.isSeated)
        assertTrue(stoodBackToPlatform.grounded)
        assertEquals(platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT, stoodBackToPlatform.z, 1e-4f)

        // Crouching avatar sitting on an elevated prim aligns to prim top and saves full standing height.
        val crouchingOnPlatform = LocalSimPhysics.step(
            onPlatform,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.UP_NEG),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        assertTrue(crouchingOnPlatform.crouching)
        assertEquals(platform.maxZ + LocalSimPhysics.CROUCH_HALF_HEIGHT, crouchingOnPlatform.z, 1e-4f)

        val crouchGroundSat = LocalSimPhysics.step(
            crouchingOnPlatform,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.SIT_ON_GROUND),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        assertTrue(crouchGroundSat.sittingOnGround)
        org.junit.Assert.assertFalse(crouchGroundSat.crouching)
        assertEquals(platform.maxZ + LocalSimPhysics.SIT_GROUND_HALF_HEIGHT, crouchGroundSat.z, 1e-4f)
        assertEquals(platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT, crouchGroundSat.standZ, 1e-4f)

        val stoodFromCrouchSit = LocalSimPhysics.step(
            crouchGroundSat,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        org.junit.Assert.assertFalse(stoodFromCrouchSit.isSeated)
        assertTrue(stoodFromCrouchSit.grounded)
        assertEquals(platform.maxZ + LocalSimPhysics.STANDING_HALF_HEIGHT, stoodFromCrouchSit.z, 1e-4f)

        // Airborne and flying avatars must ignore SIT_ON_GROUND instead of freezing in mid-air.
        val airborne = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = LocalGridServer.SPAWN_Z + 4f,
            vz = 0f,
            grounded = false,
            flying = false,
        )
        val airborneAttempt = LocalSimPhysics.step(
            airborne,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.SIT_ON_GROUND),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        org.junit.Assert.assertFalse(airborneAttempt.sittingOnGround)
        org.junit.Assert.assertFalse(airborneAttempt.grounded)
        assertTrue("Airborne avatar should continue falling under gravity", airborneAttempt.vz < 0f)
        assertTrue("Airborne avatar should descend instead of freezing", airborneAttempt.z < airborne.z)

        val flying = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = LocalGridServer.SPAWN_Z + 8f,
            grounded = false,
            flying = true,
        )
        val flyingAttempt = LocalSimPhysics.step(
            flying,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.FLY or app.linkpoint.core.net.AgentControl.SIT_ON_GROUND),
            colliders,
            LocalGridServer.TERRAIN_HEIGHT,
        )
        org.junit.Assert.assertFalse(flyingAttempt.sittingOnGround)
        assertTrue(flyingAttempt.flying)
        org.junit.Assert.assertFalse(flyingAttempt.grounded)
        assertEquals(flying.z, flyingAttempt.z, 1e-4f)
    }

    @Test
    fun flyingUpwardStopsAtSolidCeilingUnderside() {
        val terrain = LocalGridServer.TERRAIN_HEIGHT
        val ceiling = LocalSimPhysics.PrimCollider(
            localId = 100L,
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + 4.5f,
            sx = 6f,
            sy = 6f,
            sz = 1f,
        )
        val colliders = listOf(ceiling)
        var state = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + LocalSimPhysics.STANDING_HALF_HEIGHT,
            flying = true,
            grounded = false,
        )
        val flyUp = LocalSimPhysics.AvatarControlInput(
            controlFlags = app.linkpoint.core.net.AgentControl.FLY or app.linkpoint.core.net.AgentControl.UP_POS,
        )
        repeat(40) {
            state = LocalSimPhysics.step(state, flyUp, colliders, terrain)
        }
        val expectedZ = ceiling.minZ - LocalSimPhysics.STANDING_HALF_HEIGHT
        assertEquals(expectedZ, state.z, 1e-4f)
        assertEquals(0f, state.vz, 1e-4f)
        assertTrue(state.flying)
        org.junit.Assert.assertFalse(
            "Flying avatar stopped under ceiling must not intersect the ceiling prim",
            LocalSimPhysics.intersectsAnyCollider(state.x, state.y, state.z, state.halfHeight, colliders),
        )
    }

    @Test
    fun jumpingUnderThinOverhangBouncesWithoutRoofSnapping() {
        val terrain = LocalGridServer.TERRAIN_HEIGHT
        // Thin 0.2m overhang with underside at terrain + 2.5m (0.5m above standing head).
        val overhang = LocalSimPhysics.PrimCollider(
            localId = 101L,
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + 2.6f,
            sx = 6f,
            sy = 6f,
            sz = 0.2f,
        )
        val colliders = listOf(overhang)
        val expectedMaxZ = overhang.minZ - LocalSimPhysics.STANDING_HALF_HEIGHT
        var state = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + LocalSimPhysics.STANDING_HALF_HEIGHT,
            grounded = true,
        )

        var maxZ = state.z
        var hitCeilingWithZeroVz = false
        state = LocalSimPhysics.step(
            state,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.UP_POS),
            colliders,
            terrain,
        )
        maxZ = maxOf(maxZ, state.z)
        org.junit.Assert.assertFalse(
            "Jumping avatar must not intersect overhang on launch",
            LocalSimPhysics.intersectsAnyCollider(state.x, state.y, state.z, state.halfHeight, colliders),
        )

        val noInput = LocalSimPhysics.AvatarControlInput(0L)
        repeat(40) {
            state = LocalSimPhysics.step(state, noInput, colliders, terrain)
            maxZ = maxOf(maxZ, state.z)
            if (!state.grounded && kotlin.math.abs(state.z - expectedMaxZ) < 1e-4f && state.vz == 0f) {
                hitCeilingWithZeroVz = true
            }
            org.junit.Assert.assertFalse(
                "Jumping avatar must never intersect thin overhang prim",
                LocalSimPhysics.intersectsAnyCollider(state.x, state.y, state.z, state.halfHeight, colliders),
            )
            assertTrue("Avatar must never snap onto overhang roof", state.z < overhang.maxZ)
        }

        assertEquals(expectedMaxZ, maxZ, 1e-4f)
        assertTrue("Expected upward velocity to reset to 0 upon hitting overhang underside", hitCeilingWithZeroVz)
        assertTrue("Avatar should land back on the floor under gravity", state.grounded)
        assertEquals(terrain + LocalSimPhysics.STANDING_HALF_HEIGHT, state.z, 1e-4f)
        assertEquals(0f, state.vz, 1e-4f)
    }

    @Test
    fun releasingCrouchUnderLowPrimKeepsAvatarCrouchedUntilClear() {
        val terrain = LocalGridServer.TERRAIN_HEIGHT
        // Low beam with 1.5m clearance (fits crouch 1.2m, blocks standing 2.0m), spanning X in [127, 129].
        val lowBeam = LocalSimPhysics.PrimCollider(
            localId = 102L,
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + 2.0f,
            sx = 2f,
            sy = 4f,
            sz = 1f,
        )
        val colliders = listOf(lowBeam)
        var state = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + LocalSimPhysics.CROUCH_HALF_HEIGHT,
            yaw = 0f,
            grounded = true,
            crouching = true,
        )

        // Releasing UP_NEG while still under the beam must keep the avatar crouched.
        val releaseInput = LocalSimPhysics.AvatarControlInput(0L)
        repeat(5) {
            state = LocalSimPhysics.step(state, releaseInput, colliders, terrain)
            assertTrue("Avatar must remain crouched under low beam", state.crouching)
            assertEquals(terrain + LocalSimPhysics.CROUCH_HALF_HEIGHT, state.z, 1e-4f)
            org.junit.Assert.assertFalse(
                LocalSimPhysics.intersectsAnyCollider(state.x, state.y, state.z, state.halfHeight, colliders),
            )
        }

        // Walk East (+X) without holding UP_NEG until clear of lowBeam.maxX (129.0).
        val walkEast = LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.AT_POS)
        var stoodUpOnceClear = false
        repeat(40) {
            state = LocalSimPhysics.step(state, walkEast, colliders, terrain)
            org.junit.Assert.assertFalse(
                "Avatar must never intersect low beam while walking out",
                LocalSimPhysics.intersectsAnyCollider(state.x, state.y, state.z, state.halfHeight, colliders),
            )
            if (state.x - LocalSimPhysics.AVATAR_RADIUS < lowBeam.maxX) {
                assertTrue("Avatar must stay crouched while horizontally under low beam", state.crouching)
            } else if (!state.crouching) {
                stoodUpOnceClear = true
            }
        }
        assertTrue("Avatar should automatically stand once clear of low beam", stoodUpOnceClear)
        org.junit.Assert.assertFalse(state.crouching)
        assertEquals(terrain + LocalSimPhysics.STANDING_HALF_HEIGHT, state.z, 1e-4f)
    }

    @Test
    fun standUpUnderLowOverhangEntersCrouchAndHandlesPinchedClearance() {
        val terrain = LocalGridServer.TERRAIN_HEIGHT
        // Low canopy with 1.5m clearance (crouch fits, standing does not).
        val lowCanopy = LocalSimPhysics.PrimCollider(
            localId = 103L,
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + 2.0f,
            sx = 6f,
            sy = 6f,
            sz = 1f,
        )
        val lowColliders = listOf(lowCanopy)
        val crouchedUnderCanopy = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + LocalSimPhysics.CROUCH_HALF_HEIGHT,
            grounded = true,
            crouching = true,
        )

        // Ground-sit then STAND_UP under low canopy -> unseats into crouched posture.
        val groundSat = LocalSimPhysics.step(
            crouchedUnderCanopy,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.SIT_ON_GROUND),
            lowColliders,
            terrain,
        )
        assertTrue(groundSat.sittingOnGround)
        val stoodFromGround = LocalSimPhysics.step(
            groundSat,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP),
            lowColliders,
            terrain,
        )
        org.junit.Assert.assertFalse(stoodFromGround.isSeated)
        assertTrue("STAND_UP under low canopy should enter crouch", stoodFromGround.crouching)
        assertTrue(stoodFromGround.grounded)
        assertEquals(terrain + LocalSimPhysics.CROUCH_HALF_HEIGHT, stoodFromGround.z, 1e-4f)
        org.junit.Assert.assertFalse(
            "Unseated avatar must not intersect low canopy",
            LocalSimPhysics.intersectsAnyCollider(
                stoodFromGround.x,
                stoodFromGround.y,
                stoodFromGround.z,
                stoodFromGround.halfHeight,
                lowColliders,
            ),
        )

        // Prim-sit returning to stand coordinates under low canopy -> unseats into crouched posture.
        val seatPrim = LocalSimPhysics.PrimCollider(
            localId = 104L,
            x = LocalGridServer.SPAWN_X + 8f,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + 0.5f,
            sx = 1f,
            sy = 1f,
            sz = 1f,
        )
        val seatedOnPrim = LocalSimPhysics.sitOnPrim(crouchedUnderCanopy, seatPrim)
        val stoodFromPrim = LocalSimPhysics.step(
            seatedOnPrim,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP),
            listOf(lowCanopy, seatPrim),
            terrain,
        )
        org.junit.Assert.assertFalse(stoodFromPrim.isSeated)
        assertTrue("STAND_UP from prim under low canopy should enter crouch", stoodFromPrim.crouching)
        assertTrue(stoodFromPrim.grounded)
        assertEquals(terrain + LocalSimPhysics.CROUCH_HALF_HEIGHT, stoodFromPrim.z, 1e-4f)
        org.junit.Assert.assertFalse(
            LocalSimPhysics.intersectsAnyCollider(
                stoodFromPrim.x,
                stoodFromPrim.y,
                stoodFromPrim.z,
                stoodFromPrim.halfHeight,
                listOf(lowCanopy, seatPrim),
            ),
        )

        // Pinched canopy with 0.9m clearance (< 2 * CROUCH_HALF_HEIGHT): unseats and clamps Z below ceiling.
        val pinchedCanopy = LocalSimPhysics.PrimCollider(
            localId = 105L,
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + 1.4f,
            sx = 6f,
            sy = 6f,
            sz = 1f,
        )
        val pinchedGroundSat = LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = terrain + LocalSimPhysics.SIT_GROUND_HALF_HEIGHT,
            grounded = true,
            sittingOnGround = true,
            standX = LocalGridServer.SPAWN_X,
            standY = LocalGridServer.SPAWN_Y,
            standZ = terrain + LocalSimPhysics.STANDING_HALF_HEIGHT,
            supportHeight = terrain,
        )
        val stoodPinched = LocalSimPhysics.step(
            pinchedGroundSat,
            LocalSimPhysics.AvatarControlInput(app.linkpoint.core.net.AgentControl.STAND_UP),
            listOf(pinchedCanopy),
            terrain,
        )
        val expectedPinchedZ = kotlin.math.min(
            terrain + LocalSimPhysics.STANDING_HALF_HEIGHT,
            kotlin.math.max(terrain, pinchedCanopy.minZ - LocalSimPhysics.CROUCH_HALF_HEIGHT),
        )
        org.junit.Assert.assertFalse(stoodPinched.isSeated)
        assertTrue(stoodPinched.crouching)
        assertTrue(stoodPinched.grounded)
        assertEquals(expectedPinchedZ, stoodPinched.z, 1e-4f)
        assertTrue(
            "Pinched STAND_UP head must not exceed ceiling underside",
            stoodPinched.z + stoodPinched.halfHeight <= pinchedCanopy.minZ + 1e-4f,
        )
    }

    @Test
    fun rapidAgentUpdateBurstsProduceSameTravelDistanceAsSteadyUpdates() = runBlocking {
        suspend fun measureDisplacement(burstPackets: Boolean): Float {
            val dir = Files.createTempDirectory("linkpoint-rate-test").toFile()
            val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            try {
                val result = LoginClient.login(http, LoginRequest(grid, "Rate Tester", "local", deviceId = "test-device"))
                DatagramSocket().use { socket ->
                    socket.soTimeout = 100
                    val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                    val target = InetAddress.getByName(result.simIp)
                    val sid = java.util.UUID.fromString(result.sessionId)
                    val aid = java.util.UUID.fromString(result.agentId)
                    var seq = 1
                    fun sendMsg(message: Outgoing) {
                        val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                        val bytes = PacketCodec.encode(seq++, flags, message.id, message.body)
                        socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                    }
                    sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                    sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                    // Wait for initial avatar spawn and drain the 256 initial LayerData packets.
                    val buf = ByteArray(65_507)
                    val initDeadline = System.currentTimeMillis() + 3_000
                    var spawned = false
                    while (System.currentTimeMillis() < initDeadline) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                if (ObjectDecoder.decode(p.messageId, p.body)
                                        .filterIsInstance<ObjectChange.Full>()
                                        .any { it.obj.fullId == aid }
                                ) {
                                    spawned = true
                                }
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            if (spawned) break
                        }
                    }
                    assertTrue("Initial spawn missing", spawned)

                    val walkPacket = Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = app.linkpoint.core.net.AgentControl.AT_POS,
                        bodyYaw = 0f, // East (+X)
                    )
                    val stopPacket = Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = 0L,
                        bodyYaw = 0f,
                    )

                    val durationMs = 500L
                    val startMs = System.currentTimeMillis()
                    if (burstPackets) {
                        // Spam 40 packets over 500ms (~80 Hz)
                        repeat(40) {
                            sendMsg(walkPacket)
                            kotlinx.coroutines.delay(12)
                        }
                    } else {
                        // Steady 10 Hz (5 packets over 500ms)
                        repeat(5) {
                            sendMsg(walkPacket)
                            kotlinx.coroutines.delay(100)
                        }
                    }
                    val remaining = durationMs - (System.currentTimeMillis() - startMs)
                    if (remaining > 0) kotlinx.coroutines.delay(remaining)
                    sendMsg(stopPacket)
                    kotlinx.coroutines.delay(100)

                    var latestX = LocalGridServer.SPAWN_X
                    val drainDeadline = System.currentTimeMillis() + 400
                    while (System.currentTimeMillis() < drainDeadline) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .firstOrNull { it.obj.fullId == aid }
                                    ?.let { latestX = it.obj.position.x }
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            break
                        }
                    }
                    return latestX - LocalGridServer.SPAWN_X
                }
            } finally {
                server.close()
                dir.deleteRecursively()
            }
        }

        val (steadyDist, burstDist) = coroutineScope {
            val steady = async(Dispatchers.IO) { measureDisplacement(burstPackets = false) }
            val burst = async(Dispatchers.IO) { measureDisplacement(burstPackets = true) }
            steady.await() to burst.await()
        }
        assertTrue("Steady 10 Hz walk should move ~1.6m in 0.5s, got $steadyDist", steadyDist in 0.8f..2.6f)
        assertTrue("Burst 80 Hz walk should move ~1.6m in 0.5s, got $burstDist", burstDist in 0.8f..2.6f)
        assertTrue(
            "Burst distance ($burstDist) must match steady distance ($steadyDist) within tolerance (packet-rate independent)",
            kotlin.math.abs(burstDist - steadyDist) < 0.75f,
        )
    }

    @Test
    fun localGridGravitySitStandAndAvatarUpdateMotionBlock() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-physics-e2e").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "Pilot Resident", "local", deviceId = "test-device"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 150
                val target = InetAddress.getByName(result.simIp)
                val sid = java.util.UUID.fromString(result.sessionId)
                val aid = java.util.UUID.fromString(result.agentId)
                var seq = 1
                fun sendMsg(message: Outgoing) {
                    val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                    val bytes = PacketCodec.encode(seq++, flags, message.id, message.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                }
                sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                val buf = ByteArray(65_507)

                // Helper to extract raw motion block (collisionPlane, velocity) from an avatar ObjectUpdate.
                fun parseAvatarMotionBlock(body: ByteArray): Pair<FloatArray, FloatArray>? {
                    val r = WireReader(body)
                    r.u64()
                    r.u16()
                    val count = r.u8()
                    repeat(count) {
                        r.u32()
                        r.u8()
                        val fullId = r.uuid()
                        r.u32()
                        r.u8()
                        r.u8()
                        r.u8()
                        r.vec3() // scale
                        val motion = r.bin1()
                        if (fullId == aid && motion.size == 76) {
                            val mr = WireReader(motion)
                            val plane = floatArrayOf(mr.f32(), mr.f32(), mr.f32(), mr.f32())
                            mr.vec3() // pos
                            val vel = mr.vec3()
                            return plane to vel
                        }
                        return null
                    }
                    return null
                }

                // 1. Fly straight up and verify collision plane & non-zero velocity in avatarUpdate.
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = app.linkpoint.core.net.AgentControl.FLY or app.linkpoint.core.net.AgentControl.UP_POS,
                        bodyYaw = 0f,
                    ),
                )
                var sawPlane = false
                var sawNonZeroVel = false
                var highZ = LocalGridServer.SPAWN_Z
                val flyDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < flyDeadline && highZ < LocalGridServer.SPAWN_Z + 1.5f) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            parseAvatarMotionBlock(p.body)?.let { (plane, vel) ->
                                if (kotlin.math.abs(plane[2] - 1f) < 1e-3f && kotlin.math.abs(plane[3] + LocalGridServer.TERRAIN_HEIGHT) < 1e-3f) {
                                    sawPlane = true
                                }
                                if (vel[2] > 0.5f) sawNonZeroVel = true
                            }
                            ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .firstOrNull { it.obj.fullId == aid }
                                ?.let { highZ = it.obj.position.z }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("avatarUpdate must encode terrain collision plane (0, 0, 1, -TERRAIN_HEIGHT)", sawPlane)
                assertTrue("avatarUpdate must encode non-zero velocity during flight", sawNonZeroVel)
                assertTrue("Avatar should ascend while flying up", highZ >= LocalGridServer.SPAWN_Z + 1.5f)

                // 2. Turn off FLY and send NO further AgentUpdate packets — gravity should bring avatar down to TERRAIN_HEIGHT + 1f.
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = highZ,
                        controlFlags = 0L,
                        bodyYaw = 0f,
                    ),
                )
                var landedZ = highZ
                val fallDeadline = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < fallDeadline && landedZ > LocalGridServer.SPAWN_Z + 0.05f) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .firstOrNull { it.obj.fullId == aid }
                                ?.let { landedZ = it.obj.position.z }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertEquals(LocalGridServer.SPAWN_Z, landedZ, 0.05f)

                // 3. Sit on Prim 2 via AgentRequestSit + AgentSit and verify parentId == 2.
                val prim2Id = java.util.UUID(0x1234, 2L)
                sendMsg(Messages.agentRequestSit(aid, sid, prim2Id))
                sendMsg(Messages.agentSit(aid, sid))
                var seatedObj: app.linkpoint.core.scene.SimObject? = null
                val sitDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < sitDeadline && seatedObj == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            seatedObj = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .map { it.obj }
                                .firstOrNull { it.fullId == aid && it.parentId == 2L }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Expected ObjectUpdate with parentId == 2 after AgentSit", seatedObj != null)

                // 4. Stand up via AgentUpdate(STAND_UP) and verify parentId == 0.
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = app.linkpoint.core.net.AgentControl.STAND_UP,
                        bodyYaw = 0f,
                    ),
                )
                var stoodObj: app.linkpoint.core.scene.SimObject? = null
                val standDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < standDeadline && stoodObj == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            stoodObj = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .map { it.obj }
                                .firstOrNull { it.fullId == aid && it.parentId == 0L }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Expected ObjectUpdate with parentId == 0 after STAND_UP", stoodObj != null)
            }
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    private suspend fun ViewerSession.awaitSitAndScene(
        timeoutMs: Long = 8_000L,
        what: String,
        predicate: () -> Boolean,
    ) {
        if (predicate()) return
        val _ =
            kotlinx.coroutines.flow.merge(
                isSeated,
                isGroundSitting,
                scene.structuralRevision,
                scene.appearanceRevision,
            ).awaitFirst(timeoutMs = timeoutMs, what = what) { predicate() }
    }

    @Test
    fun viewerSessionSitOnObjectAndStandUpAgainstLocalGrid(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-sit-obj").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "sit-obj"))
            val agentId = UUID.fromString(login.agentId)
            session.connect(login)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val prim2Id = UUID(0x1234, 2L)
            val _ =
                session.scene.awaitSceneValue(what = "own avatar and prim 2 in scene") { scene ->
                    val me = scene.findByFullId(agentId)
                    val prim = scene.findByFullId(prim2Id)
                    if (me != null && prim != null) true else null
                }

            assertTrue(session.sitOn(prim2Id))
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "seated on prim 2") {
                val me = session.scene.findByFullId(agentId)
                session.isSeated.value && !session.isGroundSitting.value && me?.parentId == 2L
            }

            assertTrue(session.standUp())
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "stood up from prim 2") {
                val me = session.scene.findByFullId(agentId)
                !session.isSeated.value && !session.isGroundSitting.value && me?.parentId == 0L
            }
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun viewerSessionRejectsUnknownAndNullSitTargetsAgainstLocalGrid() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-sit-reject").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val notices = session.notices.recordIn(scope)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "sit-reject"))
            val agentId = UUID.fromString(login.agentId)
            session.connect(login)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val _ = session.scene.awaitSceneValue(what = "own avatar in scene") { it.findByFullId(agentId) }

            assertTrue(session.sitOn(UUID.randomUUID()))
            val _ =
                notices.awaitStateValue(timeoutMs = 3_000L, what = "sit rejection notice for unknown target") { list ->
                    list.filterIsInstance<ViewerNotice.Error>()
                        .firstOrNull { it.text.contains("Unable to sit on target object") }
                }
            assertFalse(session.isSeated.value)
            assertEquals(0L, session.scene.findByFullId(agentId)?.parentId)

            val countBeforeNull = notices.value.size
            assertTrue(session.sitOn(Messages.NULL_UUID))
            val _ =
                notices.awaitStateValue(timeoutMs = 3_000L, what = "sit rejection notice for NULL_UUID") { list ->
                    list.drop(countBeforeNull)
                        .filterIsInstance<ViewerNotice.Error>()
                        .firstOrNull { it.text.contains("Unable to sit on target object") }
                }
            assertFalse(session.isSeated.value)
            assertEquals(0L, session.scene.findByFullId(agentId)?.parentId)
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun viewerSessionGroundSitPersistsPastGraceAndClearsOnStandUpOrPrimSit(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-sit-ground").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val session = ViewerSession(
            http,
            scope,
            endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            sitTransitionGraceMs = 150L,
        )
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "sit-ground"))
            val agentId = UUID.fromString(login.agentId)
            session.connect(login)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val prim2Id = UUID(0x1234, 2L)
            val _ =
                session.scene.awaitSceneValue(what = "own avatar and prim 2 in scene") { scene ->
                    if (scene.findByFullId(agentId) != null && scene.findByFullId(prim2Id) != null) true else null
                }

            assertTrue(session.sitOnGround())
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "ground sit animation from LocalGridServer") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                AvatarAnimations.isGroundSitting(anims)
            }

            // Wait past the configured sit transition grace window (150ms) and verify Stand Up stays active.
            delay(250L)
            assertTrue("isSeated should remain true past SIT_TRANSITION_GRACE_MS", session.isSeated.value)
            assertTrue("isGroundSitting should remain true past SIT_TRANSITION_GRACE_MS", session.isGroundSitting.value)
            assertTrue(
                "Ground-sit animation should remain active",
                AvatarAnimations.isGroundSitting(session.scene.avatarAppearance(agentId)?.animations.orEmpty()),
            )

            // Stand up clears both seated state and ground-sit animation.
            assertTrue(session.standUp())
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "stand up from ground sit") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                !session.isSeated.value && !session.isGroundSitting.value && !AvatarAnimations.isGroundSitting(anims)
            }

            // Transitioning directly from ground sit to object sit clears ground-sit animation.
            assertTrue(session.sitOnGround())
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "re-entering ground sit") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                AvatarAnimations.isGroundSitting(anims)
            }
            assertTrue(session.sitOn(prim2Id))
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "switching from ground sit to prim 2") {
                val me = session.scene.findByFullId(agentId)
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                session.isSeated.value &&
                    !session.isGroundSitting.value &&
                    me?.parentId == 2L &&
                    !AvatarAnimations.isGroundSitting(anims)
            }
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun joiningVisitorReceivesExistingGroundSitAnimation(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-sit-visitor").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val sitter = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val joiner = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val sitterLogin = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "sitter"))
            val sitterId = UUID.fromString(sitterLogin.agentId)
            sitter.connect(sitterLogin)
            val _ = sitter.scene.awaitSceneValue(what = "sitter avatar in scene") { it.findByFullId(sitterId) }

            assertTrue(sitter.sitOnGround())
            sitter.awaitSitAndScene(timeoutMs = 3_000L, what = "sitter ground-sit animation") {
                val anims = sitter.scene.avatarAppearance(sitterId)?.animations.orEmpty()
                AvatarAnimations.isGroundSitting(anims)
            }

            val joinerLogin = LoginClient.login(http, LoginRequest(grid, "Grace Resident", "local", deviceId = "joiner"))
            joiner.connect(joinerLogin)
            joiner.awaitSitAndScene(timeoutMs = 4_000L, what = "joiner sees sitter ground-sit animation") {
                val anims = joiner.scene.avatarAppearance(sitterId)?.animations.orEmpty()
                AvatarAnimations.isGroundSitting(anims)
            }
        } finally {
            val _ = runCatching { joiner.logout() }
            val _ = runCatching { sitter.logout() }
            scope.cancel()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun httpWorkersAreBoundedUnderConcurrentIdleSocketsAndRejectionsReturn503() {
        val dir = Files.createTempDirectory("linkpoint-local-grid-workers").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val sockets = ArrayList<Socket>()
        try {
            val httpPort = server.endpoint.httpPort
            repeat(32) {
                sockets += Socket("127.0.0.1", httpPort).apply { soTimeout = 1_500 }
            }
            val workersField = LocalGridServer::class.java.getDeclaredField("workers").apply { isAccessible = true }
            val executor = workersField.get(server) as ThreadPoolExecutor

            // Saturate both workers and bounded queue so excess sockets hit RejectedExecutionException -> HTTP 503.
            val overflowSockets = ArrayList<Socket>()
            val probePool = java.util.concurrent.Executors.newCachedThreadPool { r ->
                Thread(r, "local-grid-503-probe").apply { isDaemon = true }
            }
            try {
                val extraCount = LocalGridServer.MAX_HTTP_WORKERS + LocalGridServer.MAX_HTTP_QUEUE_CAPACITY - sockets.size + 6
                repeat(extraCount) {
                    overflowSockets += Socket("127.0.0.1", httpPort).apply { soTimeout = 500 }
                }
                val found503 = java.util.concurrent.CompletableFuture<Boolean>()
                val remaining = java.util.concurrent.atomic.AtomicInteger(overflowSockets.size)
                for (sock in overflowSockets) {
                    val _ = probePool.submit {
                        val raw = try {
                            BufferedInputStream(sock.getInputStream()).readBytes().toString(Charsets.US_ASCII)
                        } catch (_: Exception) {
                            ""
                        }
                        if (raw.startsWith("HTTP/1.1 503 ")) {
                            val _ = found503.complete(true)
                        } else if (remaining.decrementAndGet() == 0) {
                            val _ = found503.complete(false)
                        }
                    }
                }
                val saw503 = try {
                    found503.get(2, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: Exception) {
                    false
                }
                assertTrue("Expected overloaded sockets past worker+queue cap to receive HTTP 503", saw503)

                // Verify worker thread count and executor pool size stay strictly bounded while saturated.
                val liveWorkers = Thread.getAllStackTraces().keys.count {
                    it.isAlive && it.name.startsWith("linkpoint-local-grid-http-worker-")
                }
                assertTrue(
                    "Expected at most ${LocalGridServer.MAX_HTTP_WORKERS} HTTP worker threads, saw $liveWorkers",
                    liveWorkers <= LocalGridServer.MAX_HTTP_WORKERS,
                )
                assertTrue(
                    "Executor largestPoolSize (${executor.largestPoolSize}) must not exceed ${LocalGridServer.MAX_HTTP_WORKERS}",
                    executor.largestPoolSize <= LocalGridServer.MAX_HTTP_WORKERS,
                )
            } finally {
                overflowSockets.forEach { val _ = runCatching { it.close() } }
                probePool.shutdownNow()
                val _ = probePool.awaitTermination(1, java.util.concurrent.TimeUnit.SECONDS)
            }

            // Close idle sockets and wait for the FIFO executor to drain via a barrier task before probing.
            sockets.forEach { val _ = runCatching { it.close() } }
            sockets.clear()
            val drained = java.util.concurrent.CompletableFuture<Unit>()
            assertTrue(
                "Timed out waiting for HTTP worker queue capacity after closing idle sockets",
                executor.queue.offer(
                    Runnable { val _ = drained.complete(Unit) },
                    5,
                    java.util.concurrent.TimeUnit.SECONDS,
                ),
            )
            val _ = executor.prestartCoreThread()
            drained.get(5, java.util.concurrent.TimeUnit.SECONDS)

            val infoResponse = rawHttpRequest(httpPort, "GET", "/get_grid_info")
            assertEquals("Accept loop must keep serving after overload", 200, infoResponse.status)
            assertTrue(infoResponse.body.contains("<gridnick>linkpointlocal</gridnick>"))
        } finally {
            sockets.forEach { val _ = runCatching { it.close() } }
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun loginLocksOutIpAfterFiveFailuresAndRecoversAfterCooldown() {
        val dir = Files.createTempDirectory("linkpoint-local-grid-throttle").toFile()
        var nowMs = 1_000_000L
        val inviteCode = "73190428"
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
            inviteCode = inviteCode,
            clock = { nowMs },
        ).start()
        try {
            val httpPort = server.endpoint.httpPort
            val wrongHash = LoginClient.hashPassword("00000000")
            val rightHash = LoginClient.hashPassword(inviteCode)

            // First 5 consecutive wrong invite code attempts return XML-RPC login=false (HTTP 200).
            repeat(LocalGridServer.MAX_LOGIN_FAILURES) { attempt ->
                val resp = postLoginXmlRpc(httpPort, wrongHash)
                assertEquals("Attempt ${attempt + 1} should return HTTP 200 XML-RPC failure", 200, resp.status)
                val parsed = XmlRpc.parseResponse(resp.body) as Map<*, *>
                assertEquals("false", parsed["login"])
                assertEquals("key", parsed["reason"])
            }

            // Attempts 6..10 are locked out with HTTP 429 and Retry-After.
            repeat(5) {
                val resp = postLoginXmlRpc(httpPort, wrongHash)
                assertEquals(429, resp.status)
                assertEquals("60", resp.headers["retry-after"])
            }

            // Even the correct invite code is blocked mid-cooldown, with updated Retry-After.
            nowMs += 30_000L
            val blockedValid = postLoginXmlRpc(httpPort, rightHash)
            assertEquals(429, blockedValid.status)
            assertEquals("30", blockedValid.headers["retry-after"])

            // Once the lockout window expires, a valid login succeeds.
            nowMs += 30_000L
            val recovered = postLoginXmlRpc(httpPort, rightHash)
            assertEquals(200, recovered.status)
            val recoveredParsed = XmlRpc.parseResponse(recovered.body) as Map<*, *>
            assertEquals("true", recoveredParsed["login"])

            // A successful login clears prior failures: 4 failures + 1 success + 4 failures must not lock out.
            repeat(LocalGridServer.MAX_LOGIN_FAILURES - 1) {
                assertEquals(200, postLoginXmlRpc(httpPort, wrongHash).status)
            }
            val resetSuccess = postLoginXmlRpc(httpPort, rightHash)
            assertEquals(200, resetSuccess.status)
            assertEquals("true", (XmlRpc.parseResponse(resetSuccess.body) as Map<*, *>)["login"])

            repeat(LocalGridServer.MAX_LOGIN_FAILURES - 1) {
                val resp = postLoginXmlRpc(httpPort, wrongHash)
                assertEquals(200, resp.status)
                assertEquals("false", (XmlRpc.parseResponse(resp.body) as Map<*, *>)["login"])
            }
            // 5th consecutive failure triggers lockout on the next request.
            assertEquals(200, postLoginXmlRpc(httpPort, wrongHash).status)
            assertEquals(429, postLoginXmlRpc(httpPort, wrongHash).status)
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun passwordlessLoginDoesNotRateLimitWhenInviteCodeIsNull() {
        val dir = Files.createTempDirectory("linkpoint-local-grid-no-invite").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
            inviteCode = null,
        ).start()
        try {
            val httpPort = server.endpoint.httpPort
            val arbitraryHash = LoginClient.hashPassword("anything")
            repeat(10) {
                val resp = postLoginXmlRpc(httpPort, arbitraryHash)
                assertEquals(200, resp.status)
                assertEquals("true", (XmlRpc.parseResponse(resp.body) as Map<*, *>)["login"])
            }
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    private data class RawHttpResp(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
    )

    private fun postLoginXmlRpc(httpPort: Int, passwordHash: String): RawHttpResp {
        val body = XmlRpc.methodCall(
            "login_to_simulator",
            mapOf(
                "first" to "Ada",
                "last" to "Resident",
                "passwd" to passwordHash,
            ),
        )
        return rawHttpRequest(httpPort, "POST", "/login", body, "text/xml")
    }

    private fun rawHttpRequest(
        httpPort: Int,
        method: String,
        path: String,
        body: String = "",
        contentType: String = "text/plain",
    ): RawHttpResp {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        Socket("127.0.0.1", httpPort).use { sock ->
            sock.soTimeout = 5_000
            val request = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$httpPort\r\n")
                if (bodyBytes.isNotEmpty()) {
                    append("Content-Type: $contentType\r\n")
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            val out = sock.getOutputStream()
            out.write(request.toByteArray(Charsets.US_ASCII))
            if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
            out.flush()

            val raw = BufferedInputStream(sock.getInputStream()).readBytes().toString(Charsets.UTF_8)
            val split = raw.indexOf("\r\n\r\n")
            val head = if (split >= 0) raw.substring(0, split) else raw
            val respBody = if (split >= 0) raw.substring(split + 4) else ""
            val lines = head.split("\r\n")
            val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
            val headers = HashMap<String, String>()
            lines.drop(1).forEach { line ->
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }
            return RawHttpResp(status, headers, respBody)
        }
    }

    @Test
    fun localGridServerCloseJoinsThreadsAwaitsExecutorsAndReleasesSockets() {
        val dir = Files.createTempDirectory("linkpoint-local-grid-close").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val idleClient = Socket("127.0.0.1", server.endpoint.httpPort)
        try {
            val httpPort = server.endpoint.httpPort
            val udpPort = server.endpoint.udpPort
            val acceptField = LocalGridServer::class.java.getDeclaredField("acceptThread").apply { isAccessible = true }
            val udpField = LocalGridServer::class.java.getDeclaredField("udpThread").apply { isAccessible = true }
            val workersField = LocalGridServer::class.java.getDeclaredField("workers").apply { isAccessible = true }
            val physicsField = LocalGridServer::class.java.getDeclaredField("physicsScheduler").apply { isAccessible = true }
            val acceptThread = acceptField.get(server) as Thread
            val udpThread = udpField.get(server) as Thread
            val workers = workersField.get(server) as ThreadPoolExecutor
            val physics = physicsField.get(server) as java.util.concurrent.ScheduledExecutorService

            server.close()

            assertFalse("acceptThread should be terminated after close", acceptThread.isAlive)
            assertFalse("udpThread should be terminated after close", udpThread.isAlive)
            assertTrue("workers executor should be terminated after close", workers.isTerminated)
            assertTrue("physicsScheduler should be terminated after close", physics.isTerminated)

            // Both ports must be immediately rebindable after close().
            java.net.ServerSocket(httpPort, 1, InetAddress.getByName("127.0.0.1")).close()
            DatagramSocket(udpPort, InetAddress.getByName("127.0.0.1")).close()
        } finally {
            val _ = runCatching { idleClient.close() }
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun activityTimestampUpdatesOnHttpAndUdpTraffic() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-grid-activity").toFile()
        var nowMs = 1_000L
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
            clock = { nowMs },
        ).start()
        try {
            assertEquals(1_000L, server.lastActivityAtMs)
            assertEquals(0, server.connectedPeerCount)

            nowMs = 5_000L
            val info = rawHttpRequest(server.endpoint.httpPort, "GET", "/get_grid_info")
            assertEquals(200, info.status)
            assertEquals(5_000L, server.lastActivityAtMs)

            nowMs = 9_000L
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val login = LoginClient.login(
                http,
                LoginRequest(Grid("local", "Local Region", server.endpoint.loginUrl), "Ada Resident", "local", deviceId = "test-device"),
            )
            assertEquals(9_000L, server.lastActivityAtMs)

            nowMs = 15_000L
            DatagramSocket().use { socket ->
                socket.soTimeout = 3_000
                val target = InetAddress.getByName(login.simIp)
                val msg = Messages.useCircuitCode(
                    login.circuitCode,
                    UUID.fromString(login.sessionId),
                    UUID.fromString(login.agentId),
                )
                val bytes = PacketCodec.encode(1, PacketFlags.RELIABLE, msg.id, msg.body)
                socket.send(DatagramPacket(bytes, bytes.size, target, login.simPort))

                val buf = ByteArray(65_507)
                val deadline = System.currentTimeMillis() + 3_000L
                var acked = false
                while (System.currentTimeMillis() < deadline && !acked) {
                    val dp = DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    val packet = PacketCodec.decode(buf, dp.length)
                    if (packet.messageId == Msg.PacketAck) {
                        acked = true
                    }
                }
                assertTrue("Expected PacketAck for UseCircuitCode", acked)
            }
            assertEquals(1, server.connectedPeerCount)
            assertEquals(15_000L, server.lastActivityAtMs)
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun physicsLoopRunsOnlyWhilePeersAreConnected() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-grid-physics-gate").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            assertEquals(0, server.connectedPeerCount)
            assertFalse("Physics loop must stay paused with zero peers", server.isPhysicsLoopActive)

            suspend fun connectAndThenLogout(name: String) {
                val login = LoginClient.login(http, LoginRequest(grid, name, "local", deviceId = "test-device"))
                val agentId = UUID.fromString(login.agentId)
                val sessionId = UUID.fromString(login.sessionId)
                DatagramSocket().use { socket ->
                    socket.soTimeout = 3_000
                    val target = InetAddress.getByName(login.simIp)
                    val buf = ByteArray(65_507)
                    val connectMsg = Messages.useCircuitCode(login.circuitCode, sessionId, agentId)
                    val connectBytes = PacketCodec.encode(1, PacketFlags.RELIABLE, connectMsg.id, connectMsg.body)
                    socket.send(DatagramPacket(connectBytes, connectBytes.size, target, login.simPort))

                    val connectDeadline = System.currentTimeMillis() + 3_000L
                    var connected = false
                    while (System.currentTimeMillis() < connectDeadline && !connected) {
                        val dp = DatagramPacket(buf, buf.size)
                        socket.receive(dp)
                        val packet = PacketCodec.decode(buf, dp.length)
                        if (packet.messageId == Msg.PacketAck) {
                            connected = true
                        }
                    }
                    assertTrue("Expected PacketAck for UseCircuitCode", connected)
                    assertEquals(1, server.connectedPeerCount)
                    assertTrue("Physics loop must start when a peer connects", server.isPhysicsLoopActive)

                    val logoutMsg = Messages.logoutRequest(agentId, sessionId)
                    val logoutBytes = PacketCodec.encode(2, PacketFlags.RELIABLE, logoutMsg.id, logoutMsg.body)
                    socket.send(DatagramPacket(logoutBytes, logoutBytes.size, target, login.simPort))

                    val logoutDeadline = System.currentTimeMillis() + 3_000L
                    var loggedOut = false
                    while (System.currentTimeMillis() < logoutDeadline && !loggedOut) {
                        val dp = DatagramPacket(buf, buf.size)
                        socket.receive(dp)
                        val packet = PacketCodec.decode(buf, dp.length)
                        if (packet.messageId == Msg.LogoutReply) {
                            loggedOut = true
                        }
                    }
                    assertTrue("Expected LogoutReply for LogoutRequest", loggedOut)
                    assertEquals(0, server.connectedPeerCount)
                    assertFalse("Physics loop must pause when the last peer leaves", server.isPhysicsLoopActive)
                }
            }

            connectAndThenLogout("First Visitor")
            connectAndThenLogout("Reconnecting Visitor")

            server.close()
            assertFalse("Physics loop must remain inactive after close", server.isPhysicsLoopActive)
            assertEquals(0, server.connectedPeerCount)
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun stationaryYawUpdateBroadcastsToSelfAndPeerAndHandlesWrapAround() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-grid-yaw").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val login1 = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "yaw-1"))
            val login2 = LoginClient.login(http, LoginRequest(grid, "Grace Resident", "local", deviceId = "yaw-2"))
            val aid1 = UUID.fromString(login1.agentId)
            val sid1 = UUID.fromString(login1.sessionId)
            val aid2 = UUID.fromString(login2.agentId)
            val sid2 = UUID.fromString(login2.sessionId)
            val target = InetAddress.getByName(login1.simIp)

            DatagramSocket().use { socket1 ->
                DatagramSocket().use { socket2 ->
                    socket1.soTimeout = 100
                    socket2.soTimeout = 100
                    val _ = runCatching { socket1.receiveBufferSize = 512 * 1024 }
                    val _ = runCatching { socket2.receiveBufferSize = 512 * 1024 }
                    var seq1 = 1
                    var seq2 = 1
                    fun sendMsg(socket: DatagramSocket, seq: Int, port: Int, message: Outgoing) {
                        val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                        val bytes = PacketCodec.encode(seq, flags, message.id, message.body)
                        socket.send(DatagramPacket(bytes, bytes.size, target, port))
                    }

                    fun decodeAvatarYaw(packetBody: ByteArray, targetAgentId: UUID): Float? {
                        val obj = ObjectDecoder.decode(Msg.ObjectUpdate, packetBody)
                            .filterIsInstance<ObjectChange.Full>()
                            .map { it.obj }
                            .firstOrNull { it.fullId == targetAgentId }
                            ?: return null
                        return Messages.wrapAngle(2f * atan2(obj.rotation.z, obj.rotation.w))
                    }

                    fun drainUntilQuiet(socket: DatagramSocket, requiredAgentId: UUID): Boolean {
                        val buf = ByteArray(65_507)
                        val deadline = System.currentTimeMillis() + 3_000L
                        var sawRequired = false
                        while (System.currentTimeMillis() < deadline) {
                            val dp = DatagramPacket(buf, buf.size)
                            try {
                                socket.receive(dp)
                                val p = PacketCodec.decode(buf, dp.length)
                                if (p.messageId == Msg.ObjectUpdate && decodeAvatarYaw(p.body, requiredAgentId) != null) {
                                    sawRequired = true
                                }
                            } catch (_: java.net.SocketTimeoutException) {
                                if (sawRequired) break
                            }
                        }
                        return sawRequired
                    }

                    fun awaitAvatarYaw(socket: DatagramSocket, targetAgentId: UUID, expectedYaw: Float, timeoutMs: Long = 2_000L): Float? {
                        val buf = ByteArray(65_507)
                        val deadline = System.currentTimeMillis() + timeoutMs
                        var lastYaw: Float? = null
                        while (System.currentTimeMillis() < deadline) {
                            val dp = DatagramPacket(buf, buf.size)
                            try {
                                socket.receive(dp)
                                val p = PacketCodec.decode(buf, dp.length)
                                if (p.messageId == Msg.ObjectUpdate) {
                                    val yaw = decodeAvatarYaw(p.body, targetAgentId)
                                    if (yaw != null) {
                                        lastYaw = yaw
                                        if (abs(Messages.wrapAngle(yaw - expectedYaw)) < 0.02f) {
                                            return yaw
                                        }
                                    }
                                }
                            } catch (_: java.net.SocketTimeoutException) {
                            }
                        }
                        return lastYaw
                    }

                    sendMsg(socket1, seq1++, login1.simPort, Messages.useCircuitCode(login1.circuitCode, sid1, aid1))
                    sendMsg(socket1, seq1++, login1.simPort, Messages.completeAgentMovement(aid1, sid1, login1.circuitCode))
                    sendMsg(socket2, seq2++, login2.simPort, Messages.useCircuitCode(login2.circuitCode, sid2, aid2))
                    sendMsg(socket2, seq2++, login2.simPort, Messages.completeAgentMovement(aid2, sid2, login2.circuitCode))

                    assertTrue("Peer 1 should see own spawn", drainUntilQuiet(socket1, aid1))
                    assertTrue("Peer 2 should see peer 1 spawn", drainUntilQuiet(socket2, aid1))

                    // First AgentUpdate with default yaw 0f must not trigger a spurious ObjectUpdate broadcast.
                    sendMsg(
                        socket1,
                        seq1++,
                        login1.simPort,
                        Messages.agentUpdate(
                            agentId = aid1,
                            sessionId = sid1,
                            cameraX = LocalGridServer.SPAWN_X,
                            cameraY = LocalGridServer.SPAWN_Y,
                            cameraZ = LocalGridServer.SPAWN_Z,
                            controlFlags = 0L,
                            bodyYaw = 0f,
                        ),
                    )
                    val spuriousSelf = awaitAvatarYaw(socket1, aid1, 0f, timeoutMs = 200L)
                    val spuriousPeer = awaitAvatarYaw(socket2, aid1, 0f, timeoutMs = 200L)
                    assertEquals("Default 0f first AgentUpdate should not trigger self broadcast", null, spuriousSelf)
                    assertEquals("Default 0f first AgentUpdate should not trigger peer broadcast", null, spuriousPeer)

                    // Stationary non-zero yaw update must broadcast to both self and peer on next physics tick.
                    val targetYaw = 1.25f
                    sendMsg(
                        socket1,
                        seq1++,
                        login1.simPort,
                        Messages.agentUpdate(
                            agentId = aid1,
                            sessionId = sid1,
                            cameraX = LocalGridServer.SPAWN_X,
                            cameraY = LocalGridServer.SPAWN_Y,
                            cameraZ = LocalGridServer.SPAWN_Z,
                            controlFlags = 0L,
                            bodyYaw = targetYaw,
                        ),
                    )
                    val selfYaw = awaitAvatarYaw(socket1, aid1, targetYaw)
                    val peerYaw = awaitAvatarYaw(socket2, aid1, targetYaw)
                    assertTrue("Expected self ObjectUpdate with yaw $targetYaw, got $selfYaw", selfYaw != null && abs(Messages.wrapAngle(selfYaw - targetYaw)) < 0.02f)
                    assertTrue("Expected peer ObjectUpdate with yaw $targetYaw, got $peerYaw", peerYaw != null && abs(Messages.wrapAngle(peerYaw - targetYaw)) < 0.02f)

                    // Stationary yaw update crossing +PI / -PI boundary must also broadcast cleanly.
                    val nearPosPi = 3.1f
                    sendMsg(
                        socket1,
                        seq1++,
                        login1.simPort,
                        Messages.agentUpdate(
                            agentId = aid1,
                            sessionId = sid1,
                            cameraX = LocalGridServer.SPAWN_X,
                            cameraY = LocalGridServer.SPAWN_Y,
                            cameraZ = LocalGridServer.SPAWN_Z,
                            controlFlags = 0L,
                            bodyYaw = nearPosPi,
                        ),
                    )
                    val selfPosPi = awaitAvatarYaw(socket1, aid1, nearPosPi)
                    val peerPosPi = awaitAvatarYaw(socket2, aid1, nearPosPi)
                    assertTrue("Expected self yaw near +PI, got $selfPosPi", selfPosPi != null && abs(Messages.wrapAngle(selfPosPi - nearPosPi)) < 0.02f)
                    assertTrue("Expected peer yaw near +PI, got $peerPosPi", peerPosPi != null && abs(Messages.wrapAngle(peerPosPi - nearPosPi)) < 0.02f)

                    val nearNegPi = -3.1f
                    sendMsg(
                        socket1,
                        seq1++,
                        login1.simPort,
                        Messages.agentUpdate(
                            agentId = aid1,
                            sessionId = sid1,
                            cameraX = LocalGridServer.SPAWN_X,
                            cameraY = LocalGridServer.SPAWN_Y,
                            cameraZ = LocalGridServer.SPAWN_Z,
                            controlFlags = 0L,
                            bodyYaw = nearNegPi,
                        ),
                    )
                    val selfNegPi = awaitAvatarYaw(socket1, aid1, nearNegPi)
                    val peerNegPi = awaitAvatarYaw(socket2, aid1, nearNegPi)
                    assertTrue("Expected self wrapped yaw near -PI, got $selfNegPi", selfNegPi != null && abs(Messages.wrapAngle(selfNegPi - nearNegPi)) < 0.02f)
                    assertTrue("Expected peer wrapped yaw near -PI, got $peerNegPi", peerNegPi != null && abs(Messages.wrapAngle(peerNegPi - nearNegPi)) < 0.02f)
                }
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun importedOarPrimsUpdatePhysicsColliders() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-grid-oar-collision").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            // Import an OAR with a wall at x=131 (minX=130), closer than starter East Pillar (x=134, minX=133).
            val oarBytes = ByteArrayOutputStream()
            val _ = LocalGridOarCodec.exportOar(
                regionName = "OAR Collision Region",
                prims = listOf(
                    LocalScenePrim(
                        localId = 1L,
                        name = "Imported Wall",
                        x = 131f,
                        y = 128f,
                        z = LocalGridServer.TERRAIN_HEIGHT + 1.5f,
                        sx = 2f,
                        sy = 2f,
                        sz = 3f,
                    ),
                ),
                output = oarBytes,
            )
            val importResult = server.importOar(ByteArrayInputStream(oarBytes.toByteArray()))
            assertEquals(1, importResult.prims.size)

            val login = LoginClient.login(http, LoginRequest(grid, "Walker Resident", "local", deviceId = "oar-coll"))
            val aid = UUID.fromString(login.agentId)
            val sid = UUID.fromString(login.sessionId)
            val target = InetAddress.getByName(login.simIp)

            DatagramSocket().use { socket ->
                socket.soTimeout = 100
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                var seq = 1
                fun sendMsg(message: Outgoing) {
                    val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                    val bytes = PacketCodec.encode(seq++, flags, message.id, message.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, login.simPort))
                }

                sendMsg(Messages.useCircuitCode(login.circuitCode, sid, aid))
                sendMsg(Messages.completeAgentMovement(aid, sid, login.circuitCode))

                val buf = ByteArray(65_507)
                var spawned = false
                val initDeadline = System.currentTimeMillis() + 3_000L
                while (System.currentTimeMillis() < initDeadline) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate &&
                            ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .any { it.obj.fullId == aid }
                        ) {
                            spawned = true
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        if (spawned) break
                    }
                }
                assertTrue("Initial spawn missing", spawned)

                // Walk East (+X) into the imported OAR wall at minX = 130f.
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = LocalGridServer.SPAWN_X,
                        cameraY = LocalGridServer.SPAWN_Y,
                        cameraZ = LocalGridServer.SPAWN_Z,
                        controlFlags = app.linkpoint.core.net.AgentControl.AT_POS,
                        bodyYaw = 0f,
                    ),
                )
                delay(1_200L)
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = LocalGridServer.SPAWN_X,
                        cameraY = LocalGridServer.SPAWN_Y,
                        cameraZ = LocalGridServer.SPAWN_Z,
                        controlFlags = 0L,
                        bodyYaw = 0f,
                    ),
                )
                delay(150L)

                var latestX = LocalGridServer.SPAWN_X
                val drainDeadline = System.currentTimeMillis() + 500L
                while (System.currentTimeMillis() < drainDeadline) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .firstOrNull { it.obj.fullId == aid }
                                ?.let { latestX = it.obj.position.x }
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        break
                    }
                }

                val expectedStopX = 130f - LocalSimPhysics.AVATAR_RADIUS
                assertEquals(
                    "Avatar should stop at imported OAR prim face ($expectedStopX), not walk through to starter prim",
                    expectedStopX,
                    latestX,
                    0.05f,
                )
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun viewerSessionSitsOnImportedOarPrimAndRejectsReplacedStarterPrim(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-oar-sit").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val notices = session.notices.recordIn(scope)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "oar-sit"))
            val agentId = UUID.fromString(login.agentId)
            session.connect(login)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val starterPrim2Id = UUID(0x1234, 2L)
            val _ =
                session.scene.awaitSceneValue(what = "own avatar and starter prim 2 in scene") { scene ->
                    if (scene.findByFullId(agentId) != null && scene.findByFullId(starterPrim2Id) != null) true else null
                }

            // Import an OAR that replaces the starter prims with a custom seat prim.
            val oarBytes = ByteArrayOutputStream()
            val _ = LocalGridOarCodec.exportOar(
                regionName = "OAR Sit Region",
                prims = listOf(
                    LocalScenePrim(
                        localId = 1L,
                        name = "Imported Bench",
                        x = 132f,
                        y = 128f,
                        z = LocalGridServer.TERRAIN_HEIGHT + 1f,
                        sx = 2f,
                        sy = 2f,
                        sz = 2f,
                    ),
                ),
                output = oarBytes,
            )
            val importResult = server.importOar(ByteArrayInputStream(oarBytes.toByteArray()))
            val importedPrim = importResult.prims.single()
            val importedPrimId = UUID(0x1234, importedPrim.localId)

            val _ =
                session.scene.awaitSceneValue(what = "imported OAR prim in scene") { scene ->
                    scene.findByFullId(importedPrimId)
                }

            // Sitting on the replaced starter prim must now be rejected.
            assertTrue(session.sitOn(starterPrim2Id))
            val _ =
                notices.awaitStateValue(timeoutMs = 3_000L, what = "sit rejection notice for replaced starter prim") { list ->
                    list.filterIsInstance<ViewerNotice.Error>()
                        .firstOrNull { it.text.contains("Unable to sit on target object") }
                }
            assertFalse(session.isSeated.value)
            assertEquals(0L, session.scene.findByFullId(agentId)?.parentId)

            // Sitting on the imported OAR prim must succeed and standing up restores parentId == 0.
            assertTrue(session.sitOn(importedPrimId))
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "seated on imported OAR prim") {
                val me = session.scene.findByFullId(agentId)
                session.isSeated.value && !session.isGroundSitting.value && me?.parentId == importedPrim.localId
            }

            assertTrue(session.standUp())
            session.awaitSitAndScene(timeoutMs = 3_000L, what = "stood up from imported OAR prim") {
                val me = session.scene.findByFullId(agentId)
                !session.isSeated.value && !session.isGroundSitting.value && me?.parentId == 0L
            }
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun udpInventoryHandlersRequireVerifiedPeerAndRejectBogusOrTruncatedPackets() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-grid-inv-auth").toFile()
        val server = LocalGridServer(
            dir.resolve("residents.properties"),
            advertisedHost = "127.0.0.1",
            httpPort = 0,
            udpPort = 0,
            bindAddress = "127.0.0.1",
        ).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "inv-auth"))
            val agentId = UUID.fromString(login.agentId)
            val sessionId = UUID.fromString(login.sessionId)
            val rootFolderId = UUID.fromString(login.inventoryRootId)
            val target = InetAddress.getByName(login.simIp)

            DatagramSocket().use { socket ->
                socket.soTimeout = 1_500
                var seq = 1
                fun sendMsg(message: Outgoing): Int {
                    val sentSeq = seq++
                    val flags = if (message.reliable) PacketFlags.RELIABLE else 0
                    val bytes = PacketCodec.encode(sentSeq, flags, message.id, message.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, login.simPort))
                    return sentSeq
                }
                fun sendRaw(msgId: Int, body: ByteArray, reliable: Boolean = true): Int {
                    val sentSeq = seq++
                    val flags = if (reliable) PacketFlags.RELIABLE else 0
                    val bytes = PacketCodec.encode(sentSeq, flags, msgId, body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, login.simPort))
                    return sentSeq
                }

                val buf = ByteArray(65_507)
                fun awaitPacketAck(expectedSeq: Int) {
                    val deadline = System.currentTimeMillis() + 3_000L
                    while (System.currentTimeMillis() < deadline) {
                        val dp = DatagramPacket(buf, buf.size)
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.PacketAck) {
                            val r = WireReader(p.body)
                            repeat(r.u8()) {
                                if (r.u32().toInt() == expectedSeq) return
                            }
                        }
                    }
                    throw AssertionError("Timed out waiting for PacketAck($expectedSeq)")
                }

                fun awaitInventoryDescendents(expectedFolderId: UUID): Incoming.InventoryDescendents {
                    val deadline = System.currentTimeMillis() + 3_000L
                    while (System.currentTimeMillis() < deadline) {
                        val dp = DatagramPacket(buf, buf.size)
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.InventoryDescendents) {
                            val decoded = Messages.parse(p.messageId, p.body) as Incoming.InventoryDescendents
                            if (decoded.folderId == expectedFolderId) return decoded
                        }
                    }
                    throw AssertionError("Timed out waiting for InventoryDescendents($expectedFolderId)")
                }

                // 1. Establish legitimate UDP circuit.
                val circuitSeq = sendMsg(Messages.useCircuitCode(login.circuitCode, sessionId, agentId))
                awaitPacketAck(circuitSeq)

                // Read baseline root and Notecards folders with valid credentials.
                val _ = sendMsg(Messages.fetchInventoryDescendents(agentId, sessionId, rootFolderId, ownerId = agentId))
                val baselineRoot = awaitInventoryDescendents(rootFolderId)
                val notecardsFolder = baselineRoot.folders.first { it.name == "Notecards" }
                val spoofTargetFolderId = UUID.randomUUID()

                val _ = sendMsg(Messages.fetchInventoryDescendents(agentId, sessionId, notecardsFolder.id, ownerId = agentId))
                val baselineNotecards = awaitInventoryDescendents(notecardsFolder.id)
                val starterNote = baselineNotecards.items.first { it.name == "Welcome" }

                // Drain any pending PacketAcks from the baseline fetches using a StartPingCheck fence.
                val _ = sendMsg(Messages.startPingCheck(pingId = 11))
                val preFenceDeadline = System.currentTimeMillis() + 3_000L
                var preFenceAcked = false
                while (System.currentTimeMillis() < preFenceDeadline && !preFenceAcked) {
                    val dp = DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    val p = PacketCodec.decode(buf, dp.length)
                    if (p.messageId == Msg.CompletePingCheck && p.body.isNotEmpty() && (p.body[0].toInt() and 0xFF) == 11) {
                        preFenceAcked = true
                    }
                }
                assertTrue("StartPingCheck must still answer CompletePingCheck", preFenceAcked)

                // 2. Send all ten UDP inventory messages with bogus AgentID/SessionID, plus truncated and unknown packets.
                val bogusAgentId = UUID.randomUUID()
                val bogusSessionId = UUID.randomUUID()
                val canaryFolderId = UUID.randomUUID()

                val rejectedSeqs = mutableSetOf<Int>()
                rejectedSeqs += sendMsg(Messages.createInventoryFolder(bogusAgentId, bogusSessionId, canaryFolderId, rootFolderId, "CANARY_UNVERIFIED_FOLDER"))
                rejectedSeqs += sendMsg(Messages.createInventoryFolder(agentId, bogusSessionId, UUID.randomUUID(), rootFolderId, "CANARY_WRONG_SESSION"))
                rejectedSeqs += sendMsg(Messages.createInventoryFolder(bogusAgentId, sessionId, UUID.randomUUID(), rootFolderId, "CANARY_WRONG_AGENT"))
                rejectedSeqs += sendMsg(Messages.updateInventoryFolder(bogusAgentId, bogusSessionId, notecardsFolder.id, rootFolderId, "RENAMED_BY_SPOOF"))
                rejectedSeqs += sendMsg(Messages.moveInventoryFolder(bogusAgentId, bogusSessionId, notecardsFolder.id, spoofTargetFolderId))
                rejectedSeqs += sendMsg(Messages.removeInventoryFolder(bogusAgentId, bogusSessionId, notecardsFolder.id))
                rejectedSeqs += sendMsg(Messages.purgeInventoryDescendents(bogusAgentId, bogusSessionId, notecardsFolder.id))
                rejectedSeqs += sendMsg(Messages.moveInventoryItem(bogusAgentId, bogusSessionId, starterNote.id, spoofTargetFolderId, "MOVED_BY_SPOOF"))
                rejectedSeqs += sendMsg(Messages.copyInventoryItem(bogusAgentId, bogusSessionId, starterNote.id, notecardsFolder.id, "COPIED_BY_SPOOF"))
                rejectedSeqs += sendMsg(Messages.removeInventoryItem(bogusAgentId, bogusSessionId, starterNote.id))
                rejectedSeqs += sendMsg(
                    Messages.linkInventoryItem(
                        agentId = bogusAgentId,
                        sessionId = bogusSessionId,
                        folderId = notecardsFolder.id,
                        oldItemId = starterNote.id,
                        assetType = 24,
                        invType = 7,
                        name = "LINKED_BY_SPOOF",
                    ),
                )
                rejectedSeqs += sendMsg(Messages.fetchInventoryDescendents(bogusAgentId, bogusSessionId, rootFolderId, ownerId = agentId))
                rejectedSeqs += sendMsg(
                    Messages.fetchInventoryDescendents(
                        agentId = bogusAgentId,
                        sessionId = bogusSessionId,
                        folderId = LocalGridServer.LIBRARY_ROOT_ID,
                        ownerId = LocalGridServer.LIBRARY_OWNER_ID,
                    ),
                )
                // Truncated payloads (< 32 bytes) must drop cleanly without PacketAck or crashing serveUdp.
                rejectedSeqs += sendRaw(Msg.CreateInventoryFolder, ByteArray(0))
                rejectedSeqs += sendRaw(Msg.FetchInventoryDescendents, ByteArray(16))
                // Unknown/unhandled message ID must be dropped by else -> null without PacketAck.
                rejectedSeqs += sendRaw(Msg.EstateCovenantRequest, ByteArray(32))

                // Use StartPingCheck as a FIFO fence: every preceding packet has been processed once CompletePingCheck arrives.
                val _ = sendMsg(Messages.startPingCheck(pingId = 42))
                val fenceDeadline = System.currentTimeMillis() + 3_000L
                var sawFenceReply = false
                val unexpectedAcks = mutableListOf<Int>()
                var sawUnexpectedInventoryReply = false
                while (System.currentTimeMillis() < fenceDeadline && !sawFenceReply) {
                    val dp = DatagramPacket(buf, buf.size)
                    socket.receive(dp)
                    val p = PacketCodec.decode(buf, dp.length)
                    when (p.messageId) {
                        Msg.PacketAck -> {
                            val r = WireReader(p.body)
                            repeat(r.u8()) {
                                val acked = r.u32().toInt()
                                if (acked in rejectedSeqs) unexpectedAcks += acked
                            }
                        }

                        Msg.InventoryDescendents -> sawUnexpectedInventoryReply = true

                        Msg.CompletePingCheck -> {
                            if (p.body.isNotEmpty() && (p.body[0].toInt() and 0xFF) == 42) {
                                sawFenceReply = true
                            }
                        }
                    }
                }
                assertTrue("Expected CompletePingCheck(42) after rejected packets", sawFenceReply)
                assertEquals("Rejected inventory/truncated/unknown packets must not receive PacketAck", emptyList<Int>(), unexpectedAcks)
                assertFalse("Unverified FetchInventoryDescendents must not receive InventoryDescendents reply", sawUnexpectedInventoryReply)

                // 3. Legitimate CreateInventoryFolder and FetchInventoryDescendents still succeed.
                val validFolderId = UUID.randomUUID()
                val validCreateSeq = sendMsg(Messages.createInventoryFolder(agentId, sessionId, validFolderId, rootFolderId, "Legit Folder"))
                awaitPacketAck(validCreateSeq)

                val _ = sendMsg(Messages.fetchInventoryDescendents(agentId, sessionId, rootFolderId, ownerId = agentId))
                val afterRoot = awaitInventoryDescendents(rootFolderId)
                assertTrue("Legitimate folder should be created", afterRoot.folders.any { it.id == validFolderId && it.name == "Legit Folder" })
                assertFalse("Bogus canary folder must not exist", afterRoot.folders.any { it.id == canaryFolderId || it.name.startsWith("CANARY_") })
                assertTrue("Notecards folder must remain unmutated in root", afterRoot.folders.any { it.id == notecardsFolder.id && it.name == "Notecards" })

                val _ = sendMsg(Messages.fetchInventoryDescendents(agentId, sessionId, notecardsFolder.id, ownerId = agentId))
                val afterNotecards = awaitInventoryDescendents(notecardsFolder.id)
                assertEquals(
                    "Notecards items must be unchanged after spoofed mutations",
                    baselineNotecards.items.map { it.id to it.name }.toSet(),
                    afterNotecards.items.map { it.id to it.name }.toSet(),
                )

                // Legitimate library FetchInventoryDescendents with valid caller AgentID/SessionID still succeeds.
                val _ = sendMsg(
                    Messages.fetchInventoryDescendents(
                        agentId = agentId,
                        sessionId = sessionId,
                        folderId = LocalGridServer.LIBRARY_ROOT_ID,
                        ownerId = LocalGridServer.LIBRARY_OWNER_ID,
                    ),
                )
                val libraryDescendents = awaitInventoryDescendents(LocalGridServer.LIBRARY_ROOT_ID)
                assertEquals(LocalGridServer.LIBRARY_OWNER_ID, libraryDescendents.ownerId)
                assertTrue("Library root should still return folders for verified caller", libraryDescendents.folders.isNotEmpty())
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun seatedAvatarReportsWorldCoordsAnimAndClearsOnStandUp() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-sit-world-coords").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "Sit Tester", "local", deviceId = "test-device"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 100
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                val target = InetAddress.getByName(result.simIp)
                val sid = UUID.fromString(result.sessionId)
                val aid = UUID.fromString(result.agentId)
                var seq = 0
                fun sendMsg(msg: app.linkpoint.core.net.Outgoing) {
                    val bytes = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                }

                sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                val buf = ByteArray(65_507)
                var sawInitialAvatar = false
                val initDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < initDeadline && !sawInitialAvatar) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            sawInitialAvatar = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .any { it.obj.fullId == aid && it.obj.parentId == 0L }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Expected initial ObjectUpdate for avatar", sawInitialAvatar)

                // 1. Sit on Prim 2 (height 3m, center (134, 128, 25.5)).
                val prim2Id = UUID(0x1234, 2L)
                sendMsg(Messages.agentRequestSit(aid, sid, prim2Id))
                sendMsg(Messages.agentSit(aid, sid))

                var sitResponse: app.linkpoint.core.net.Incoming.AvatarSitResponse? = null
                var seatedObj: app.linkpoint.core.scene.SimObject? = null
                var seatedAnim: app.linkpoint.core.net.Incoming.AvatarAnimation? = null
                val sitDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < sitDeadline && (sitResponse == null || seatedObj == null || seatedAnim == null)) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        when (p.messageId) {
                            Msg.AvatarSitResponse -> {
                                val parsed = Messages.parse(p.messageId, p.body) as? app.linkpoint.core.net.Incoming.AvatarSitResponse
                                if (parsed?.targetId == prim2Id) sitResponse = parsed
                            }

                            Msg.ObjectUpdate -> {
                                ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .map { it.obj }
                                    .firstOrNull { it.fullId == aid && it.parentId == 2L }
                                    ?.let { seatedObj = it }
                            }

                            Msg.AvatarAnimation -> {
                                val parsed = Messages.parse(p.messageId, p.body) as? app.linkpoint.core.net.Incoming.AvatarAnimation
                                if (parsed != null && parsed.avatarId == aid && AvatarAnimations.PRIM_SIT_ID in parsed.animations) {
                                    seatedAnim = parsed
                                }
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                val resp = requireNotNull(sitResponse) { "Expected AvatarSitResponse for Prim 2" }
                assertEquals(2.0f, resp.sitPosition.z, 1e-4f)
                val obj = requireNotNull(seatedObj) { "Expected ObjectUpdate with parentId == 2 after AgentSit" }
                assertEquals(2L, obj.parentId)
                assertEquals(0f, obj.position.x, 1e-4f)
                assertEquals(0f, obj.position.y, 1e-4f)
                assertEquals(2.0f, obj.position.z, 1e-4f)
                assertTrue("Expected AvatarAnimation with ANIM_AGENT_SIT", seatedAnim != null)

                // 2. ChatFromSimulator and MapItemReply(AGENT_LOCATIONS) must report Prim 2 world coordinates.
                sendMsg(Messages.chatFromViewer(aid, sid, "Seated hello", 1, 0))
                val regionHandle = ((LocalGridServer.REGION_X.toLong() * 256L) shl 32) or
                    ((LocalGridServer.REGION_Y.toLong() * 256L) and 0xFFFFFFFFL)
                sendMsg(Messages.mapItemRequest(aid, sid, app.linkpoint.core.net.MapItemType.AGENT_LOCATIONS, regionHandle))

                var chatPos: FloatArray? = null
                var mapItem: app.linkpoint.core.net.MapItemInfo? = null
                val queryDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < queryDeadline && (chatPos == null || mapItem == null)) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        when (p.messageId) {
                            Msg.ChatFromSimulator -> {
                                val parsed = Messages.parse(p.messageId, p.body) as? app.linkpoint.core.net.Incoming.ChatFromSimulator
                                if (parsed?.message == "Seated hello") chatPos = parsed.position
                            }

                            Msg.MapItemReply -> {
                                val parsed = Messages.parse(p.messageId, p.body) as? app.linkpoint.core.net.Incoming.MapItems
                                if (parsed?.itemType == app.linkpoint.core.net.MapItemType.AGENT_LOCATIONS) {
                                    mapItem = parsed.items.firstOrNull { it.id == aid }
                                }
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                val pos = requireNotNull(chatPos) { "Expected ChatFromSimulator while seated" }
                assertEquals(134f, pos[0], 0.05f)
                assertEquals(128f, pos[1], 0.05f)
                assertEquals(27.5f, pos[2], 0.05f)
                val agentMapItem = requireNotNull(mapItem) { "Expected MapItemReply(AGENT_LOCATIONS) entry for seated avatar" }
                assertEquals(LocalGridServer.REGION_X.toLong() * 256L + 134L, agentMapItem.globalX)
                assertEquals(LocalGridServer.REGION_Y.toLong() * 256L + 128L, agentMapItem.globalY)

                // 3. Stand up clears sit animation and restores parentId == 0.
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = app.linkpoint.core.net.AgentControl.STAND_UP,
                        bodyYaw = 0f,
                    ),
                )
                var clearedAnim = false
                var stoodObj: app.linkpoint.core.scene.SimObject? = null
                val standDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < standDeadline && (!clearedAnim || stoodObj == null)) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        when (p.messageId) {
                            Msg.AvatarAnimation -> {
                                val parsed = Messages.parse(p.messageId, p.body) as? app.linkpoint.core.net.Incoming.AvatarAnimation
                                if (parsed != null && parsed.avatarId == aid && parsed.animations == listOf(AvatarAnimations.STAND_ID)) {
                                    clearedAnim = true
                                }
                            }

                            Msg.ObjectUpdate -> {
                                ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .map { it.obj }
                                    .firstOrNull { it.fullId == aid && it.parentId == 0L }
                                    ?.let { stoodObj = it }
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Expected AvatarAnimation clearing sit animation on STAND_UP", clearedAnim)
                assertTrue("Expected ObjectUpdate restoring parentId == 0 on STAND_UP", stoodObj != null)
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun elevatedPlatformGroundingEncodesPrimSupportPlaneInObjectUpdate() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-platform-grounding").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "Platform Tester", "local", deviceId = "test-device"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 100
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                val target = InetAddress.getByName(result.simIp)
                val sid = UUID.fromString(result.sessionId)
                val aid = UUID.fromString(result.agentId)
                var seq = 0
                fun sendMsg(msg: app.linkpoint.core.net.Outgoing) {
                    val bytes = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                }

                sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                val buf = ByteArray(65_507)
                fun parseCollisionPlane(body: ByteArray): FloatArray? {
                    val r = WireReader(body)
                    r.u64()
                    r.u16()
                    val count = r.u8()
                    repeat(count) {
                        r.u32()
                        r.u8()
                        val fullId = r.uuid()
                        r.u32()
                        r.u8()
                        r.u8()
                        r.u8()
                        r.vec3()
                        val motion = r.bin1()
                        if (fullId == aid && motion.size == 76) {
                            val mr = WireReader(motion)
                            return floatArrayOf(mr.f32(), mr.f32(), mr.f32(), mr.f32())
                        }
                        return null
                    }
                    return null
                }

                // 1. Fly up above West Platform (localId = 3, center (122, 128, 25), top = 26.0m).
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = 25f,
                        controlFlags = app.linkpoint.core.net.AgentControl.FLY or app.linkpoint.core.net.AgentControl.UP_POS,
                        bodyYaw = 0f,
                    ),
                )
                var currentZ = LocalGridServer.SPAWN_Z
                val riseDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < riseDeadline && currentZ < 27.5f) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .firstOrNull { it.obj.fullId == aid }
                                ?.let { currentZ = it.obj.position.z }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Avatar should rise above West Platform top", currentZ >= 27.5f)

                // 2. Fly west (-X) over West Platform center (x = 122, y = 128).
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = 128f,
                        cameraY = 128f,
                        cameraZ = currentZ,
                        controlFlags = app.linkpoint.core.net.AgentControl.FLY or app.linkpoint.core.net.AgentControl.AT_POS,
                        bodyYaw = kotlin.math.PI.toFloat(),
                    ),
                )
                var currentX = LocalGridServer.SPAWN_X
                val moveDeadline = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < moveDeadline && currentX > 122.5f) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .firstOrNull { it.obj.fullId == aid }
                                ?.let { currentX = it.obj.position.x }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Avatar should reach West Platform X footprint (<= 122.5), got $currentX", currentX <= 122.5f)

                // 3. Stop flying and land on West Platform; verify collision plane (0, 0, 1, -26.0).
                sendMsg(
                    Messages.agentUpdate(
                        agentId = aid,
                        sessionId = sid,
                        cameraX = currentX,
                        cameraY = 128f,
                        cameraZ = currentZ,
                        controlFlags = 0L,
                        bodyYaw = kotlin.math.PI.toFloat(),
                    ),
                )
                var landedOnPlatform = false
                var platformPlane: FloatArray? = null
                val landDeadline = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < landDeadline && (!landedOnPlatform || platformPlane == null)) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            val plane = parseCollisionPlane(p.body)
                            val obj = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .firstOrNull { it.obj.fullId == aid }
                                ?.obj
                            if (obj != null && abs(obj.position.z - 27.0f) < 0.05f) {
                                landedOnPlatform = true
                                if (plane != null) platformPlane = plane
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Avatar should land on West Platform top at z == 27.0m", landedOnPlatform)
                val plane = requireNotNull(platformPlane) { "Expected ObjectUpdate collision plane on West Platform" }
                assertEquals(0f, plane[0], 1e-3f)
                assertEquals(0f, plane[1], 1e-3f)
                assertEquals(1f, plane[2], 1e-3f)
                assertEquals(-26.0f, plane[3], 1e-3f)
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun teleportLocationRequestMovesAvatarAndClampsBounds() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-tp-location").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "TP Walker", "local", deviceId = "tp-loc"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 100
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                val target = InetAddress.getByName(result.simIp)
                val sid = UUID.fromString(result.sessionId)
                val aid = UUID.fromString(result.agentId)
                var seq = 0
                fun sendMsg(msg: Outgoing): Int {
                    val sentSeq = ++seq
                    val bytes = PacketCodec.encode(sentSeq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                    return sentSeq
                }

                val _ = sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                val _ = sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                val buf = ByteArray(65_507)
                var sawInitial = false
                val initDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < initDeadline && !sawInitial) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.ObjectUpdate) {
                            sawInitial = ObjectDecoder.decode(p.messageId, p.body)
                                .filterIsInstance<ObjectChange.Full>()
                                .any { it.obj.fullId == aid }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Expected initial ObjectUpdate for avatar", sawInitial)

                // 1. Same-region teleport to open coordinates.
                val tpSeq = sendMsg(
                    Messages.teleportLocationRequest(
                        aid,
                        sid,
                        LocalGridServer.LOCAL_REGION_HANDLE,
                        180f,
                        190f,
                        40f,
                    ),
                )
                var acked = false
                var arrived: Incoming.TeleportLocal? = null
                var updatedObj: app.linkpoint.core.scene.SimObject? = null
                val tpDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < tpDeadline && (!acked || arrived == null || updatedObj == null)) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        when (p.messageId) {
                            Msg.PacketAck -> {
                                val r = WireReader(p.body)
                                repeat(r.u8()) {
                                    if (r.u32().toInt() == tpSeq) acked = true
                                }
                            }

                            Msg.TeleportLocal -> {
                                arrived = Messages.parse(p.messageId, p.body) as? Incoming.TeleportLocal
                            }

                            Msg.ObjectUpdate -> {
                                ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .map { it.obj }
                                    .firstOrNull { it.fullId == aid && abs(it.position.x - 180f) < 0.05f && abs(it.position.y - 190f) < 0.05f }
                                    ?.let { updatedObj = it }
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                assertTrue("Expected PacketAck for TeleportLocationRequest", acked)
                val tpLocal = requireNotNull(arrived) { "Expected TeleportLocal reply" }
                assertEquals(180f, tpLocal.position[0], 1e-3f)
                assertEquals(190f, tpLocal.position[1], 1e-3f)
                assertEquals(40f, tpLocal.position[2], 1e-3f)
                assertTrue("Expected ObjectUpdate at teleport destination", updatedObj != null)

                // 2. Out-of-bounds coordinates clamp cleanly to region limits and terrain floor.
                val _ = sendMsg(
                    Messages.teleportLocationRequest(
                        aid,
                        sid,
                        LocalGridServer.LOCAL_REGION_HANDLE,
                        999f,
                        -50f,
                        5f,
                    ),
                )
                var clamped: Incoming.TeleportLocal? = null
                val clampDeadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < clampDeadline && clamped == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.TeleportLocal) {
                            clamped = Messages.parse(p.messageId, p.body) as? Incoming.TeleportLocal
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                val clampedTp = requireNotNull(clamped) { "Expected TeleportLocal for clamped destination" }
                assertEquals(LocalSimPhysics.REGION_MAX, clampedTp.position[0], 1e-3f)
                assertEquals(LocalSimPhysics.REGION_MIN, clampedTp.position[1], 1e-3f)
                assertEquals(LocalGridServer.SPAWN_Z, clampedTp.position[2], 1e-3f)
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun viewerSessionLocalAndHomeTeleportsCompleteWithoutTimeout(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-session-tp").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "tp-session"))
            val agentId = UUID.fromString(login.agentId)
            session.connect(login)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            val _ = session.scene.awaitSceneValue(what = "own avatar in scene") { it.findByFullId(agentId) }

            // 1. Fast local teleport completes and updates agentPosition.
            assertTrue(session.teleportLocal(175f, 165f, 25f))
            val arrivedLocal = session.agentPosition.awaitStateValue(timeoutMs = 3_000L, what = "teleportLocal arrival") { pos ->
                pos?.takeIf { abs(it.x - 175f) < 0.1f && abs(it.y - 165f) < 0.1f }
            }
            assertEquals(175f, arrivedLocal.x, 0.1f)
            assertEquals(165f, arrivedLocal.y, 0.1f)

            // 2. Same-region teleportByRegionHandle completes and clears teleportSession.
            session.teleportByRegionHandle(LocalGridServer.LOCAL_REGION_HANDLE, 90f, 110f, 25f, LocalGridServer.REGION_NAME)
            val arrivedHandle = session.agentPosition.awaitStateValue(timeoutMs = 3_000L, what = "teleportByRegionHandle arrival") { pos ->
                pos?.takeIf { abs(it.x - 90f) < 0.1f && abs(it.y - 110f) < 0.1f }
            }
            assertEquals(90f, arrivedHandle.x, 0.1f)
            assertEquals(110f, arrivedHandle.y, 0.1f)
            val _ = session.teleportSession.awaitStateValue(timeoutMs = 3_000L, what = "teleportSession cleared") { st ->
                if (st == null) true else null
            }

            // 3. Teleport Home returns immediately to default spawn (SPAWN_X, SPAWN_Y, SPAWN_Z).
            session.teleportHome()
            val arrivedHome = session.agentPosition.awaitStateValue(timeoutMs = 3_000L, what = "teleportHome arrival") { pos ->
                pos?.takeIf {
                    abs(it.x - LocalGridServer.SPAWN_X) < 0.1f &&
                        abs(it.y - LocalGridServer.SPAWN_Y) < 0.1f &&
                        abs(it.z - LocalGridServer.SPAWN_Z) < 0.1f
                }
            }
            assertEquals(LocalGridServer.SPAWN_X, arrivedHome.x, 0.1f)
            assertEquals(LocalGridServer.SPAWN_Y, arrivedHome.y, 0.1f)
            assertEquals(LocalGridServer.SPAWN_Z, arrivedHome.z, 0.1f)
            val _ = session.teleportSession.awaitStateValue(timeoutMs = 3_000L, what = "home teleportSession cleared") { st ->
                if (st == null) true else null
            }
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun teleportWhileSeatedUnseatsAvatarAndBroadcastsToVisitors() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-tp-seated").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val sitterLogin = LoginClient.login(http, LoginRequest(grid, "Sitter Resident", "local", deviceId = "tp-sit-1"))
            val visitorLogin = LoginClient.login(http, LoginRequest(grid, "Visitor Resident", "local", deviceId = "tp-sit-2"))
            val sitterId = UUID.fromString(sitterLogin.agentId)
            val sitterSid = UUID.fromString(sitterLogin.sessionId)
            val visitorId = UUID.fromString(visitorLogin.agentId)
            val visitorSid = UUID.fromString(visitorLogin.sessionId)

            DatagramSocket().use { sitterSock ->
                DatagramSocket().use { visitorSock ->
                    sitterSock.soTimeout = 100
                    visitorSock.soTimeout = 100
                    val _ = runCatching { sitterSock.receiveBufferSize = 512 * 1024 }
                    val _ = runCatching { visitorSock.receiveBufferSize = 512 * 1024 }
                    val target = InetAddress.getByName(sitterLogin.simIp)
                    var sitterSeq = 0
                    var visitorSeq = 0
                    fun sendSitter(msg: Outgoing) {
                        val bytes = PacketCodec.encode(++sitterSeq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                        sitterSock.send(DatagramPacket(bytes, bytes.size, target, sitterLogin.simPort))
                    }
                    fun sendVisitor(msg: Outgoing) {
                        val bytes = PacketCodec.encode(++visitorSeq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                        visitorSock.send(DatagramPacket(bytes, bytes.size, target, visitorLogin.simPort))
                    }

                    sendSitter(Messages.useCircuitCode(sitterLogin.circuitCode, sitterSid, sitterId))
                    sendSitter(Messages.completeAgentMovement(sitterId, sitterSid, sitterLogin.circuitCode))
                    sendVisitor(Messages.useCircuitCode(visitorLogin.circuitCode, visitorSid, visitorId))
                    sendVisitor(Messages.completeAgentMovement(visitorId, visitorSid, visitorLogin.circuitCode))

                    val buf = ByteArray(65_507)
                    // Wait until visitor sees sitter initially.
                    var visitorSawSitter = false
                    val joinDeadline = System.currentTimeMillis() + 2_000
                    while (System.currentTimeMillis() < joinDeadline && !visitorSawSitter) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            visitorSock.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                visitorSawSitter = ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .any { it.obj.fullId == sitterId }
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Visitor should see sitter initially", visitorSawSitter)

                    // Sit on Prim 2.
                    val prim2Id = UUID(0x1234, 2L)
                    sendSitter(Messages.agentRequestSit(sitterId, sitterSid, prim2Id))
                    sendSitter(Messages.agentSit(sitterId, sitterSid))
                    var sitterSeated = false
                    val sitDeadline = System.currentTimeMillis() + 2_000
                    while (System.currentTimeMillis() < sitDeadline && !sitterSeated) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            sitterSock.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.ObjectUpdate) {
                                sitterSeated = ObjectDecoder.decode(p.messageId, p.body)
                                    .filterIsInstance<ObjectChange.Full>()
                                    .any { it.obj.fullId == sitterId && it.obj.parentId == 2L }
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Sitter should be seated on Prim 2", sitterSeated)

                    // Teleport while seated to (150, 160, 25).
                    sendSitter(
                        Messages.teleportLocationRequest(
                            sitterId,
                            sitterSid,
                            LocalGridServer.LOCAL_REGION_HANDLE,
                            150f,
                            160f,
                            25f,
                        ),
                    )

                    var sitterTpLocal: Incoming.TeleportLocal? = null
                    var sitterUnseatedObj = false
                    var sitterClearedAnim = false
                    val sitterDeadline = System.currentTimeMillis() + 2_000
                    while (System.currentTimeMillis() < sitterDeadline && (sitterTpLocal == null || !sitterUnseatedObj || !sitterClearedAnim)) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            sitterSock.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            when (p.messageId) {
                                Msg.TeleportLocal -> {
                                    sitterTpLocal = Messages.parse(p.messageId, p.body) as? Incoming.TeleportLocal
                                }

                                Msg.ObjectUpdate -> {
                                    if (ObjectDecoder.decode(p.messageId, p.body)
                                            .filterIsInstance<ObjectChange.Full>()
                                            .any {
                                                it.obj.fullId == sitterId &&
                                                    it.obj.parentId == 0L &&
                                                    abs(it.obj.position.x - 150f) < 0.05f &&
                                                    abs(it.obj.position.y - 160f) < 0.05f
                                            }
                                    ) {
                                        sitterUnseatedObj = true
                                    }
                                }

                                Msg.AvatarAnimation -> {
                                    val anim = Messages.parse(p.messageId, p.body) as? Incoming.AvatarAnimation
                                    if (anim != null && anim.avatarId == sitterId && anim.animations == listOf(AvatarAnimations.STAND_ID)) {
                                        sitterClearedAnim = true
                                    }
                                }
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Expected TeleportLocal for seated sitter", sitterTpLocal != null)
                    assertTrue("Expected unseated ObjectUpdate for sitter at destination", sitterUnseatedObj)
                    assertTrue("Expected cleared AvatarAnimation for sitter", sitterClearedAnim)

                    var visitorSawUnseated = false
                    var visitorSawClearedAnim = false
                    val visitorDeadline = System.currentTimeMillis() + 2_000
                    while (System.currentTimeMillis() < visitorDeadline && (!visitorSawUnseated || !visitorSawClearedAnim)) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            visitorSock.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            when (p.messageId) {
                                Msg.ObjectUpdate -> {
                                    if (ObjectDecoder.decode(p.messageId, p.body)
                                            .filterIsInstance<ObjectChange.Full>()
                                            .any {
                                                it.obj.fullId == sitterId &&
                                                    it.obj.parentId == 0L &&
                                                    abs(it.obj.position.x - 150f) < 0.05f &&
                                                    abs(it.obj.position.y - 160f) < 0.05f
                                            }
                                    ) {
                                        visitorSawUnseated = true
                                    }
                                }

                                Msg.AvatarAnimation -> {
                                    val anim = Messages.parse(p.messageId, p.body) as? Incoming.AvatarAnimation
                                    if (anim != null && anim.avatarId == sitterId && anim.animations == listOf(AvatarAnimations.STAND_ID)) {
                                        visitorSawClearedAnim = true
                                    }
                                }
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    assertTrue("Visitor should receive unseated ObjectUpdate at new position", visitorSawUnseated)
                    assertTrue("Visitor should receive cleared sit AvatarAnimation", visitorSawClearedAnim)
                }
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun teleportIntoSceneColliderNudgesLandingClearOfColliders() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-tp-collider").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "Collider Tester", "local", deviceId = "tp-col"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 100
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                val target = InetAddress.getByName(result.simIp)
                val sid = UUID.fromString(result.sessionId)
                val aid = UUID.fromString(result.agentId)
                var seq = 0
                fun sendMsg(msg: Outgoing) {
                    val bytes = PacketCodec.encode(++seq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                }
                sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                val buf = ByteArray(65_507)
                // Teleport directly into the center of East Pillar (134, 128, 25).
                assertTrue(
                    LocalSimPhysics.intersectsAnyCollider(
                        134f,
                        128f,
                        25f,
                        LocalSimPhysics.STANDING_HALF_HEIGHT,
                        LocalGridServer.SCENE_COLLIDERS,
                    ),
                )
                sendMsg(
                    Messages.teleportLocationRequest(
                        aid,
                        sid,
                        LocalGridServer.LOCAL_REGION_HANDLE,
                        134f,
                        128f,
                        25f,
                    ),
                )
                var arrived: Incoming.TeleportLocal? = null
                val deadline = System.currentTimeMillis() + 2_000
                while (System.currentTimeMillis() < deadline && arrived == null) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.TeleportLocal) {
                            arrived = Messages.parse(p.messageId, p.body) as? Incoming.TeleportLocal
                        }
                    } catch (_: java.net.SocketTimeoutException) { }
                }
                val tp = requireNotNull(arrived) { "Expected TeleportLocal reply when nudging clear of collider" }
                assertTrue("X within bounds", tp.position[0] in LocalSimPhysics.REGION_MIN..LocalSimPhysics.REGION_MAX)
                assertTrue("Y within bounds", tp.position[1] in LocalSimPhysics.REGION_MIN..LocalSimPhysics.REGION_MAX)
                assertTrue("Z within bounds", tp.position[2] in LocalGridServer.SPAWN_Z..LocalSimPhysics.MAX_ALTITUDE)
                assertFalse(
                    "Resolved landing position (${tp.position[0]}, ${tp.position[1]}, ${tp.position[2]}) must be clear of sceneColliders",
                    LocalSimPhysics.intersectsAnyCollider(
                        tp.position[0],
                        tp.position[1],
                        tp.position[2],
                        LocalSimPhysics.STANDING_HALF_HEIGHT,
                        LocalGridServer.SCENE_COLLIDERS,
                    ),
                )
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun teleportRejectsUnknownRegionUnknownLandmarkMalformedPayloadsAndUnverifiedPeers() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-tp-failures").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
        try {
            val result = LoginClient.login(http, LoginRequest(grid, "Failure Tester", "local", deviceId = "tp-fail"))
            DatagramSocket().use { socket ->
                socket.soTimeout = 100
                val _ = runCatching { socket.receiveBufferSize = 512 * 1024 }
                val target = InetAddress.getByName(result.simIp)
                val sid = UUID.fromString(result.sessionId)
                val aid = UUID.fromString(result.agentId)
                var seq = 0
                fun sendMsg(msg: Outgoing): Int {
                    val sentSeq = ++seq
                    val bytes = PacketCodec.encode(sentSeq, if (msg.reliable) PacketFlags.RELIABLE else 0, msg.id, msg.body)
                    socket.send(DatagramPacket(bytes, bytes.size, target, result.simPort))
                    return sentSeq
                }
                fun awaitTeleportFailed(timeoutMs: Long = 2_000L): Incoming.TeleportFailed {
                    val buf = ByteArray(65_507)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        val dp = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(dp)
                            val p = PacketCodec.decode(buf, dp.length)
                            if (p.messageId == Msg.TeleportFailed) {
                                val parsed = Messages.parse(p.messageId, p.body) as? Incoming.TeleportFailed
                                if (parsed != null) return parsed
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                    }
                    throw AssertionError("Expected TeleportFailed reply within ${timeoutMs}ms")
                }

                val _ = sendMsg(Messages.useCircuitCode(result.circuitCode, sid, aid))
                val _ = sendMsg(Messages.completeAgentMovement(aid, sid, result.circuitCode))

                // 1. Unknown external region handle -> CODE_NO_HOST.
                val externalHandle = ((1001L * 256L) shl 32) or (1001L * 256L)
                val _ = sendMsg(Messages.teleportLocationRequest(aid, sid, externalHandle, 128f, 128f, 25f))
                assertEquals(TeleportMessages.CODE_NO_HOST, awaitTeleportFailed().reason)

                // 2. Unknown non-null landmark UUID -> CODE_LANDMARK_NOT_FOUND.
                val _ = sendMsg(Messages.teleportLandmark(aid, sid, UUID.randomUUID()))
                assertEquals(TeleportMessages.CODE_LANDMARK_NOT_FOUND, awaitTeleportFailed().reason)

                // 3. Non-finite coordinates -> CODE_INVALID_TELEPORT.
                val _ = sendMsg(
                    Messages.teleportLocationRequest(
                        aid,
                        sid,
                        LocalGridServer.LOCAL_REGION_HANDLE,
                        Float.NaN,
                        128f,
                        25f,
                    ),
                )
                assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, awaitTeleportFailed().reason)

                // 4. Truncated TeleportLocationRequest body (only AgentData + 8 bytes) -> CODE_INVALID_TELEPORT.
                val truncatedLoc = Outgoing(
                    Msg.TeleportLocationRequest,
                    WireWriter().uuid(aid).uuid(sid).u64(LocalGridServer.LOCAL_REGION_HANDLE).toByteArray(),
                    true,
                )
                val _ = sendMsg(truncatedLoc)
                assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, awaitTeleportFailed().reason)

                // 5. Truncated TeleportLandmarkRequest body (only AgentData + 4 bytes) -> CODE_INVALID_TELEPORT.
                val truncatedLm = Outgoing(
                    Msg.TeleportLandmarkRequest,
                    WireWriter().uuid(aid).uuid(sid).u32(0L).toByteArray(),
                    true,
                )
                val _ = sendMsg(truncatedLm)
                assertEquals(TeleportMessages.CODE_INVALID_TELEPORT, awaitTeleportFailed().reason)

                // 6. Unverified peer (wrong session UUID) is dropped before PacketAck or TeleportLocal.
                val badSeq = sendMsg(
                    Messages.teleportLocationRequest(
                        aid,
                        UUID.randomUUID(),
                        LocalGridServer.LOCAL_REGION_HANDLE,
                        200f,
                        200f,
                        25f,
                    ),
                )
                val buf = ByteArray(65_507)
                val dropDeadline = System.currentTimeMillis() + 400
                while (System.currentTimeMillis() < dropDeadline) {
                    val dp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(dp)
                        val p = PacketCodec.decode(buf, dp.length)
                        if (p.messageId == Msg.PacketAck) {
                            val r = WireReader(p.body)
                            repeat(r.u8()) {
                                assertNotEquals("Unverified teleport must not be acked", badSeq, r.u32().toInt())
                            }
                        }
                        assertNotEquals("Unverified teleport must not reply with TeleportLocal", Msg.TeleportLocal, p.messageId)
                        assertNotEquals("Unverified teleport must not reply with TeleportFailed", Msg.TeleportFailed, p.messageId)
                    } catch (_: java.net.SocketTimeoutException) { }
                }
            }
        } finally {
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun animationsForMapsAllPhysicsStatesAndPriorities() {
        val base = app.linkpoint.core.sim.LocalSimPhysics.AvatarPhysicsState(
            x = LocalGridServer.SPAWN_X,
            y = LocalGridServer.SPAWN_Y,
            z = LocalGridServer.SPAWN_Z,
            supportHeight = LocalGridServer.TERRAIN_HEIGHT,
        )

        // Prim sit takes highest priority over ground sit, flight, and movement.
        assertEquals(
            listOf(AvatarAnimations.PRIM_SIT_ID),
            LocalGridServer.animationsFor(base.copy(seatedOnLocalId = 2L, sittingOnGround = true, flying = true, vx = 5f)),
        )
        // Ground sit takes priority over flight, airborne, crouch, and speed.
        assertEquals(
            listOf(AvatarAnimations.SIT_GROUND_IDS.first()),
            LocalGridServer.animationsFor(base.copy(sittingOnGround = true, flying = true, crouching = true, vx = 5f)),
        )
        // Flying states: FLY > HOVER_UP / HOVER_DOWN > HOVER.
        assertEquals(
            listOf(AvatarAnimations.FLY_ID),
            LocalGridServer.animationsFor(base.copy(flying = true, grounded = false, vx = 0.2f, vz = 5f)),
        )
        assertEquals(
            listOf(AvatarAnimations.HOVER_UP_ID),
            LocalGridServer.animationsFor(base.copy(flying = true, grounded = false, vz = 0.5f)),
        )
        assertEquals(
            listOf(AvatarAnimations.HOVER_DOWN_ID),
            LocalGridServer.animationsFor(base.copy(flying = true, grounded = false, vz = -0.5f)),
        )
        assertEquals(
            listOf(AvatarAnimations.HOVER_ID),
            LocalGridServer.animationsFor(base.copy(flying = true, grounded = false, vx = 0.05f, vz = 0.05f)),
        )
        // Airborne non-flying states: JUMP when vz > 0, FALL otherwise.
        assertEquals(
            listOf(AvatarAnimations.JUMP_ID),
            LocalGridServer.animationsFor(base.copy(grounded = false, vz = 2.0f)),
        )
        assertEquals(
            listOf(AvatarAnimations.FALL_ID),
            LocalGridServer.animationsFor(base.copy(grounded = false, vz = 0f)),
        )
        assertEquals(
            listOf(AvatarAnimations.FALL_ID),
            LocalGridServer.animationsFor(base.copy(grounded = false, vz = -3.0f)),
        )
        // Grounded crouch states.
        assertEquals(
            listOf(AvatarAnimations.CROUCH_ID),
            LocalGridServer.animationsFor(base.copy(crouching = true, vx = 0f, vy = 0f)),
        )
        assertEquals(
            listOf(AvatarAnimations.CROUCH_WALK_ID),
            LocalGridServer.animationsFor(base.copy(crouching = true, vx = 1.8f)),
        )
        // Grounded locomotion speeds.
        assertEquals(
            listOf(AvatarAnimations.STAND_ID),
            LocalGridServer.animationsFor(base.copy(vx = 0.05f, vy = 0.05f)),
        )
        assertEquals(
            listOf(AvatarAnimations.WALK_ID),
            LocalGridServer.animationsFor(base.copy(vx = 3.2f)),
        )
        assertEquals(
            listOf(AvatarAnimations.RUN_ID),
            LocalGridServer.animationsFor(base.copy(vx = 5.2f)),
        )

        // Walking off an elevated prim edge transitions directly into FALL_ID and lands back to STAND_ID.
        val platform = app.linkpoint.core.sim.LocalSimPhysics.PrimCollider(
            localId = 99L,
            x = 128f,
            y = 128f,
            z = LocalGridServer.TERRAIN_HEIGHT + 2f,
            sx = 2f,
            sy = 2f,
            sz = 4f,
        )
        var state = base.copy(
            x = platform.maxX + app.linkpoint.core.sim.LocalSimPhysics.AVATAR_RADIUS - 0.05f,
            y = platform.y,
            z = platform.maxZ + app.linkpoint.core.sim.LocalSimPhysics.STANDING_HALF_HEIGHT,
            supportHeight = platform.maxZ,
            grounded = true,
        )
        state = app.linkpoint.core.sim.LocalSimPhysics.step(
            state = state,
            input = app.linkpoint.core.sim.LocalSimPhysics.AvatarControlInput(
                controlFlags = app.linkpoint.core.net.AgentControl.AT_POS,
            ),
            colliders = listOf(platform),
            terrainHeight = LocalGridServer.TERRAIN_HEIGHT,
        )
        assertFalse("Expected avatar to become airborne after stepping off prim edge", state.grounded)
        assertTrue("Expected downward velocity after stepping off prim edge", state.vz < 0f)
        assertEquals(listOf(AvatarAnimations.FALL_ID), LocalGridServer.animationsFor(state))

        var ticks = 0
        while (!state.grounded && ticks < 200) {
            state = app.linkpoint.core.sim.LocalSimPhysics.step(
                state = state,
                input = app.linkpoint.core.sim.LocalSimPhysics.AvatarControlInput(),
                colliders = listOf(platform),
                terrainHeight = LocalGridServer.TERRAIN_HEIGHT,
            )
            ticks++
        }
        assertTrue("Expected avatar to land on terrain", state.grounded)
        assertEquals(listOf(AvatarAnimations.STAND_ID), LocalGridServer.animationsFor(state))
    }

    @Test
    fun spawnAndVisitorReceiveInitialStandAnimation(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-spawn-stand").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val first = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val second = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val firstLogin = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "stand-1"))
            val firstId = UUID.fromString(firstLogin.agentId)
            first.connect(firstLogin)
            assertEquals(ConnectionState.CONNECTED, first.state.value)

            first.awaitSitAndScene(timeoutMs = 3_000L, what = "initial STAND_ID on spawn") {
                first.scene.avatarAppearance(firstId)?.animations == listOf(AvatarAnimations.STAND_ID)
            }

            val secondLogin = LoginClient.login(http, LoginRequest(grid, "Grace Resident", "local", deviceId = "stand-2"))
            val secondId = UUID.fromString(secondLogin.agentId)
            second.connect(secondLogin)
            assertEquals(ConnectionState.CONNECTED, second.state.value)

            second.awaitSitAndScene(timeoutMs = 4_000L, what = "second avatar sees self and visitor STAND_ID") {
                second.scene.avatarAppearance(secondId)?.animations == listOf(AvatarAnimations.STAND_ID) &&
                    second.scene.avatarAppearance(firstId)?.animations == listOf(AvatarAnimations.STAND_ID)
            }
            first.awaitSitAndScene(timeoutMs = 4_000L, what = "first avatar sees joining visitor STAND_ID") {
                first.scene.avatarAppearance(secondId)?.animations == listOf(AvatarAnimations.STAND_ID)
            }
        } finally {
            val _ = runCatching { second.logout() }
            val _ = runCatching { first.logout() }
            scope.cancel()
            server.close()
            val _ = dir.deleteRecursively()
        }
    }

    @Test
    fun locomotionTransitionsEmitAnimationsAndReconcileViewerSessionPosture(): Unit = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-local-locomotion-anims").toFile()
        val server = LocalGridServer(dir.resolve("residents.properties"), "127.0.0.1", httpPort = 0, udpPort = 0).start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val grid = Grid("local", "Local Region", server.endpoint.loginUrl)
            val login = LoginClient.login(http, LoginRequest(grid, "Ada Resident", "local", deviceId = "locomotion"))
            val agentId = UUID.fromString(login.agentId)
            session.connect(login)
            assertEquals(ConnectionState.CONNECTED, session.state.value)

            suspend fun awaitAnimAndPosture(what: String, predicate: () -> Boolean) {
                if (predicate()) return
                val _ = kotlinx.coroutines.flow.merge(
                    session.locomotion,
                    session.isFlying,
                    session.scene.appearanceRevision,
                ).awaitFirst(timeoutMs = 4_000L, what = what) { predicate() }
            }

            // 1. Spawn emits STAND_ID.
            awaitAnimAndPosture("initial STAND_ID") {
                session.scene.avatarAppearance(agentId)?.animations == listOf(AvatarAnimations.STAND_ID)
            }

            // 2. Walk -> WALK_ID.
            session.setMovement(forward = 1, strafe = 0, yaw = 0f)
            awaitAnimAndPosture("WALK_ID while walking") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.WALK_ID) &&
                    AvatarAnimations.classify(anims, 0f) == app.linkpoint.core.scene.AvatarMotionPose.WALK
            }

            // 3. Run -> RUN_ID.
            session.setMovement(forward = 1, strafe = 0, yaw = 0f, fast = true)
            awaitAnimAndPosture("RUN_ID while running") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.RUN_ID) &&
                    AvatarAnimations.classify(anims, 0f) == app.linkpoint.core.scene.AvatarMotionPose.RUN
            }

            // 4. Stop -> STAND_ID.
            session.setMovement(forward = 0, strafe = 0, yaw = 0f)
            awaitAnimAndPosture("STAND_ID after stopping") {
                session.scene.avatarAppearance(agentId)?.animations == listOf(AvatarAnimations.STAND_ID)
            }

            // 5. Crouch -> CROUCH_ID and ViewerSession.locomotion.isCrouching.
            session.setMovement(forward = 0, strafe = 0, up = -1, yaw = 0f)
            awaitAnimAndPosture("CROUCH_ID and isCrouching") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                val loco = session.locomotion.value
                anims == listOf(AvatarAnimations.CROUCH_ID) && loco.isCrouching && !loco.isCrouchWalking
            }

            // 6. Crouch-walk -> CROUCH_WALK_ID and ViewerSession.locomotion.isCrouchWalking.
            session.setMovement(forward = 1, strafe = 0, up = -1, yaw = 0f)
            awaitAnimAndPosture("CROUCH_WALK_ID and isCrouchWalking") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                val loco = session.locomotion.value
                anims == listOf(AvatarAnimations.CROUCH_WALK_ID) && loco.isCrouchWalking && !loco.isCrouching
            }

            // 7. Release crouch -> STAND_ID clears crouch flags.
            session.setMovement(forward = 0, strafe = 0, up = 0, yaw = 0f)
            awaitAnimAndPosture("STAND_ID clears crouch posture") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                val loco = session.locomotion.value
                anims == listOf(AvatarAnimations.STAND_ID) && !loco.isCrouching && !loco.isCrouchWalking
            }

            // 8. Jump -> JUMP_ID -> FALL_ID -> STAND_ID.
            session.setMovement(forward = 0, strafe = 0, up = 1, yaw = 0f)
            awaitAnimAndPosture("JUMP_ID and isJumping") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.JUMP_ID) && session.locomotion.value.isJumping
            }
            session.setMovement(forward = 0, strafe = 0, up = 0, yaw = 0f)
            awaitAnimAndPosture("FALL_ID and isFalling after jump apex") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.FALL_ID) && session.locomotion.value.isFalling
            }
            awaitAnimAndPosture("STAND_ID after landing from jump") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                val loco = session.locomotion.value
                anims == listOf(AvatarAnimations.STAND_ID) && !loco.isJumping && !loco.isFalling
            }

            // 9. Fly / hover transitions -> HOVER_UP_ID, FLY_ID, HOVER_ID, HOVER_DOWN_ID, then FALL_ID -> STAND_ID.
            session.setMovement(forward = 0, strafe = 0, up = 1, yaw = 0f, fly = true)
            awaitAnimAndPosture("HOVER_UP_ID while ascending in flight") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.HOVER_UP_ID) && session.isFlying.value
            }
            // Gain a bit of altitude so descending stays above ground for HOVER_DOWN_ID.
            val _ = session.scene.awaitSceneValue(timeoutMs = 3_000L, what = "altitude gain during flight") { scene ->
                val z = scene.findByFullId(agentId)?.position?.z ?: 0f
                if (z > LocalGridServer.SPAWN_Z + 1.5f) z else null
            }
            session.setMovement(forward = 1, strafe = 0, up = 0, yaw = 0f, fly = true)
            awaitAnimAndPosture("FLY_ID while flying horizontally") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.FLY_ID) && session.isFlying.value
            }
            session.setMovement(forward = 0, strafe = 0, up = 0, yaw = 0f, fly = true)
            awaitAnimAndPosture("HOVER_ID while hovering in place") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.HOVER_ID) && session.isFlying.value
            }
            session.setMovement(forward = 0, strafe = 0, up = -1, yaw = 0f, fly = true)
            awaitAnimAndPosture("HOVER_DOWN_ID while descending in flight") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.HOVER_DOWN_ID) && session.isFlying.value
            }
            session.setMovement(forward = 0, strafe = 0, up = 0, yaw = 0f, fly = false)
            awaitAnimAndPosture("STAND_ID and isFlying == false after ending flight") {
                val anims = session.scene.avatarAppearance(agentId)?.animations.orEmpty()
                anims == listOf(AvatarAnimations.STAND_ID) && !session.isFlying.value && !session.locomotion.value.isFalling
            }
        } finally {
            val _ = runCatching { session.logout() }
            scope.cancel()
            server.close()
            val _ = dir.deleteRecursively()
        }
    }
}
