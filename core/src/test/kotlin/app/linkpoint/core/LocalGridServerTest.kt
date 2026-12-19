package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.XmlRpc
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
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
            executor.execute { val _ = drained.complete(Unit) }
            drained.get(2, java.util.concurrent.TimeUnit.SECONDS)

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
                                if (parsed != null && parsed.avatarId == aid && parsed.animations.isEmpty()) {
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
}
