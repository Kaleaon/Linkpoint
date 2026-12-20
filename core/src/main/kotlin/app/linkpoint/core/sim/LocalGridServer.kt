package app.linkpoint.core.sim

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.XmlRpc
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.SimStatId
import app.linkpoint.core.model.TeleportMessages
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarAnimations
import app.linkpoint.core.terrain.BitWriter
import app.linkpoint.core.terrain.TerrainDecoder
import app.linkpoint.core.tools.MapTiles
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A deliberately small, single-region OpenSimulator-compatible runtime for Linkpoint visitors.
 *
 * This is a protocol sandbox, not a general OpenSim replacement: it implements the XML-RPC
 * login, seed capabilities, a small inventory tree, one UDP region, prim/avatar updates and
 * nearby chat. Script execution, physics, uploads and crossings are not implemented.
 */
class LocalGridServer(
    private val storageFile: File,
    private val advertisedHost: String,
    private val httpPort: Int = DEFAULT_HTTP_PORT,
    private val udpPort: Int = DEFAULT_UDP_PORT,
    private val bindAddress: String = "127.0.0.1",
    private val inviteCode: String? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AutoCloseable {
    data class Endpoint(val host: String, val httpPort: Int, val udpPort: Int) {
        val loginUrl: String get() = "http://$host:$httpPort/login"
    }

    private class AccountInventory(ownerId: UUID, rootId: UUID, isLibrary: Boolean = false) {
        val lock = Any()
        val folders = LinkedHashMap<UUID, InventoryFolder>()
        val items = LinkedHashMap<UUID, InventoryItem>()

        init {
            if (isLibrary) {
                folders[rootId] = InventoryFolder(rootId, UUID(0, 0), "Library", 8, 1)
                val texturesId = childId(rootId, "Textures")
                val notecardsId = childId(rootId, "Notecards")
                val scriptsId = childId(rootId, "Scripts")
                val clothingId = childId(rootId, "Clothing")
                folders[texturesId] = InventoryFolder(texturesId, rootId, "Textures", 0, 1)
                folders[notecardsId] = InventoryFolder(notecardsId, rootId, "Notecards", 7, 1)
                folders[scriptsId] = InventoryFolder(scriptsId, rootId, "Scripts", 10, 1)
                folders[clothingId] = InventoryFolder(clothingId, rootId, "Clothing", 5, 1)
                addStarterItem(ownerId, texturesId, "Library Grid Texture", 0, "Grid Library starter texture")
                addStarterItem(ownerId, notecardsId, "Library Welcome Note", 7, "Grid Library welcome notecard")
                addStarterItem(ownerId, scriptsId, "Library Hello Script", 10, "Grid Library sample LSL script")
                addStarterItem(ownerId, clothingId, "Library Starter Shirt", 5, "Grid Library starter clothing", invType = 18)
            } else {
                folders[rootId] = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
                val objectsId = childId(rootId, "Objects")
                val notecardsId = childId(rootId, "Notecards")
                val texturesId = childId(rootId, "Textures")
                folders[objectsId] = InventoryFolder(objectsId, rootId, "Objects", 6, 1)
                folders[notecardsId] = InventoryFolder(notecardsId, rootId, "Notecards", 7, 1)
                folders[texturesId] = InventoryFolder(texturesId, rootId, "Textures", 0, 1)
                addStarterItem(ownerId, objectsId, "Starter cube", 6)
                addStarterItem(ownerId, notecardsId, "Welcome", 7)
                addStarterItem(ownerId, texturesId, "Local texture", 0)
            }
        }

        private fun childId(root: UUID, name: String) = UUID.nameUUIDFromBytes("$root:$name".toByteArray(Charsets.UTF_8))

        private fun addStarterItem(
            ownerId: UUID,
            folderId: UUID,
            name: String,
            type: Int,
            description: String = "Local region starter item",
            invType: Int = type,
        ) {
            val itemId = UUID.nameUUIDFromBytes("$folderId:$name".toByteArray(Charsets.UTF_8))
            val assetId = UUID.nameUUIDFromBytes("$itemId:asset".toByteArray(Charsets.UTF_8))
            items[itemId] = InventoryItem(
                id = itemId,
                parentId = folderId,
                name = name,
                assetType = type,
                invType = invType,
                description = description,
                assetId = assetId,
                ownerId = ownerId,
                creatorId = ownerId,
            )
        }

        fun subtreeIds(rootFolderId: UUID): Set<UUID> {
            val result = LinkedHashSet<UUID>()
            val queue = ArrayDeque<UUID>()
            queue.add(rootFolderId)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                if (result.add(current)) {
                    folders.values.filter { it.parentId == current }.forEach { queue.add(it.id) }
                }
            }
            return result
        }
    }

    private data class Account(
        val id: UUID,
        val first: String,
        val last: String,
        val root: UUID,
        val passwordHash: String? = null,
        val inventory: AccountInventory = AccountInventory(id, root),
    )

    private class Peer(
        val account: Account,
        val session: UUID,
        val circuitCode: Int,
        val capabilityToken: String,
        @Volatile var remote: InetSocketAddress,
        @Volatile var movementCompleted: Boolean = false,
        var physics: LocalSimPhysics.AvatarPhysicsState = defaultSpawnState(),
        var input: LocalSimPhysics.AvatarControlInput = LocalSimPhysics.AvatarControlInput(),
        var lastPacketYaw: Float = 0f,
        var hasPacketYaw: Boolean = false,
        var yawDirty: Boolean = false,
        var pendingSitTargetId: UUID? = null,
        var pendingSitOffsetX: Float = 0f,
        var pendingSitOffsetY: Float = 0f,
        var pendingSitOffsetZ: Float = 0.55f,
    )

    private data class AuthFailureBucket(
        val failures: Int,
        val blockedUntilMs: Long,
        val lastFailureAtMs: Long,
    )

    private val accountByName = ConcurrentHashMap<String, Account>()
    private val peerByCircuit = ConcurrentHashMap<Int, Peer>()
    private val peerByAgent = ConcurrentHashMap<UUID, Peer>()
    private val capabilityOwners = ConcurrentHashMap<String, Account>()
    private val loginFailures = ConcurrentHashMap<String, AuthFailureBucket>()
    private val libraryInventory = AccountInventory(LIBRARY_OWNER_ID, LIBRARY_ROOT_ID, isLibrary = true)
    private val sceneObjects = CopyOnWriteArrayList<LocalScenePrim>(DEFAULT_SCENE_PRIMS)

    @Volatile private var sceneColliders: List<LocalSimPhysics.PrimCollider> = SCENE_COLLIDERS
    private val activeHttpSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val sequence = AtomicInteger()
    private val httpWorkerIds = AtomicInteger()

    @Volatile var lastActivityAtMs: Long = clock()

    @Volatile private var lastSimStatsSentAtMs: Long = 0L
    private val localMapTilePng: ByteArray by lazy { generateTerrainMapTilePng() }
    private val workers: ExecutorService = ThreadPoolExecutor(
        MAX_HTTP_WORKERS,
        MAX_HTTP_WORKERS,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(MAX_HTTP_QUEUE_CAPACITY),
        { runnable ->
            Thread(runnable, "linkpoint-local-grid-http-worker-${httpWorkerIds.incrementAndGet()}").apply {
                isDaemon = true
            }
        },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply {
        allowCoreThreadTimeOut(true)
    }
    private val physicsLock = Any()
    private var physicsScheduler: ScheduledExecutorService? = null
    private var physicsTask: ScheduledFuture<*>? = null

    @Volatile private var running = false
    private var http: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var acceptThread: Thread? = null
    private var udpThread: Thread? = null

    val endpoint: Endpoint get() = Endpoint(advertisedHost, http?.localPort ?: httpPort, udp?.localPort ?: udpPort)
    val connectedPeerCount: Int get() = peerByAgent.size
    internal val isPhysicsLoopActive: Boolean
        get() = synchronized(physicsLock) {
            physicsTask?.let { !it.isCancelled && !it.isDone } == true
        }

    @Synchronized
    fun start(): LocalGridServer {
        check(!running) { "Local simulator is already running" }
        loadAccounts()
        val address = InetAddress.getByName(bindAddress)
        val httpSocket = ServerSocket()
        val udpSocket = DatagramSocket(null)
        try {
            httpSocket.reuseAddress = true
            httpSocket.bind(InetSocketAddress(address, httpPort), 32)
            udpSocket.reuseAddress = true
            udpSocket.bind(InetSocketAddress(address, udpPort))
        } catch (e: Exception) {
            httpSocket.close()
            udpSocket.close()
            throw e
        }
        http = httpSocket
        udp = udpSocket
        lastActivityAtMs = clock()
        running = true
        acceptThread = Thread(::acceptHttp, "linkpoint-local-grid-http").apply {
            isDaemon = true
            start()
        }
        udpThread = Thread(::serveUdp, "linkpoint-local-grid-udp").apply {
            isDaemon = true
            start()
        }
        val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "linkpoint-local-grid-physics").apply { isDaemon = true }
        }
        synchronized(physicsLock) {
            physicsScheduler = scheduler
            physicsTask = null
        }
        return this
    }

    /** Lists all persisted local resident accounts. */
    fun listAccounts(): List<LocalGridAccountInfo> = accountByName.values
        .map { LocalGridAccountInfo(it.id, it.root, it.first, it.last, it.passwordHash) }
        .sortedBy { it.fullName.lowercase() }

    /** Creates a new local resident account with an optional per-account password and persists it. */
    fun createAccount(first: String, last: String, password: String? = null): LocalGridAccountInfo {
        val created = LocalGridAccountStore.createAccount(storageFile, first, last, password)
        val key = LocalGridAccountStore.accountKey(created.firstName, created.lastName)
        accountByName[key] = Account(
            id = created.id,
            first = created.firstName,
            last = created.lastName,
            root = created.rootFolderId,
            passwordHash = created.passwordHash,
        )
        return created
    }

    /** Resets the password for an existing local resident account and persists it. */
    fun resetPassword(first: String, last: String, newPassword: String): LocalGridAccountInfo {
        val updated = LocalGridAccountStore.resetPassword(storageFile, first, last, newPassword)
        val key = LocalGridAccountStore.accountKey(updated.firstName, updated.lastName)
        accountByName.compute(key) { _, prev ->
            if (prev != null) {
                prev.copy(passwordHash = updated.passwordHash)
            } else {
                Account(
                    id = updated.id,
                    first = updated.firstName,
                    last = updated.lastName,
                    root = updated.rootFolderId,
                    passwordHash = updated.passwordHash,
                )
            }
        }
        return updated
    }

    /** Returns a snapshot of the local region's hosted scene prims. */
    fun sceneObjectsSnapshot(): List<LocalScenePrim> = sceneObjects.toList()

    /** Exports the local region's current scene prims into a `.oar` archive stream. */
    fun exportOar(output: OutputStream): OarExportResult = LocalGridOarCodec.exportOar(
        regionName = REGION_NAME,
        prims = sceneObjects.toList(),
        output = output,
    )

    /** Imports scene prims from a `.oar` archive stream and broadcasts them to connected peers. */
    fun importOar(input: InputStream): OarImportResult {
        val result = LocalGridOarCodec.importOar(input)
        if (result.prims.isNotEmpty()) {
            val newColliders = result.prims.map {
                LocalSimPhysics.PrimCollider(it.localId, it.x, it.y, it.z, it.sx, it.sy, it.sz)
            }
            sceneObjects.clear()
            sceneObjects.addAll(result.prims)
            sceneColliders = newColliders
            val peers = peerByAgent.values.toList()
            for (peer in peers) {
                for (prim in result.prims) {
                    send(peer, primitiveUpdate(prim))
                }
            }
        }
        return result
    }

    private fun loadAccounts() {
        if (!storageFile.isFile) return
        val values = Properties()
        storageFile.inputStream().use(values::load)
        for ((key, value) in values) {
            val name = key.toString()
            val display = value.toString()
            if (name.isBlank()) continue
            val parsed = LocalGridAccountStore.parseLine(display)
            if (parsed != null) {
                accountByName[name] = Account(
                    id = parsed.id,
                    first = parsed.firstName,
                    last = parsed.lastName,
                    root = parsed.rootFolderId,
                    passwordHash = parsed.passwordHash,
                )
                continue
            }
            val parts = display.split(' ', limit = 2)
            if (parts.size == 2) {
                accountByName[name] = account(parts[0], parts[1])
            }
        }
    }

    private fun persistAccounts() {
        storageFile.parentFile?.mkdirs()
        val values = Properties()
        accountByName.forEach { (key, user) ->
            values[key] = LocalGridAccountStore.formatLine(
                LocalGridAccountInfo(user.id, user.root, user.first, user.last, user.passwordHash),
            )
        }
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.outputStream().use { values.store(it, "Linkpoint local region residents") }
        if (!tmp.renameTo(storageFile)) {
            tmp.copyTo(storageFile, overwrite = true)
            val _ = tmp.delete()
        }
    }

    private fun account(first: String, last: String): Account {
        val key = "${first.lowercase()} ${last.lowercase()}"
        return accountByName.computeIfAbsent(key) {
            Account(
                id = UUID.randomUUID(),
                first = first,
                last = last,
                root = UUID.randomUUID(),
            )
        }
    }

    private fun acceptHttp() {
        while (running) {
            try {
                val client = http?.accept() ?: return
                lastActivityAtMs = clock()
                activeHttpSockets.add(client)
                try {
                    workers.execute {
                        try {
                            client.use { socket ->
                                if (!running) return@use
                                try {
                                    handleHttp(socket)
                                } catch (_: java.io.IOException) {
                                    // Client disconnected or timed out while reading/writing HTTP traffic.
                                }
                            }
                        } finally {
                            activeHttpSockets.remove(client)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    activeHttpSockets.remove(client)
                    client.use { rejected ->
                        if (running) {
                            try {
                                rejected.soTimeout = 1_000
                                writeHttp(
                                    rejected,
                                    503,
                                    "text/plain",
                                    "Local region is busy. Please retry.".toByteArray(Charsets.UTF_8),
                                )
                            } catch (_: java.io.IOException) {
                                // Ignore write failures on overloaded or closed sockets.
                            }
                        }
                    }
                }
            } catch (_: SocketException) {
                if (running) close()
                return
            } catch (_: java.io.IOException) {
                if (running) close()
                return
            }
        }
    }

    private data class HttpRequest(val method: String, val path: String, val body: ByteArray)

    private fun handleHttp(socket: Socket) {
        socket.soTimeout = 12_000
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input, MAX_HEADER_BYTES) ?: return
        val requestParts = requestLine.split(' ', limit = 3)
        if (requestParts.size != 3) return writeHttp(socket, 400, "text/plain", "Bad request".toByteArray())
        val headers = HashMap<String, String>()
        var headerBytes = requestLine.length
        while (true) {
            val line = readLine(input, MAX_HEADER_BYTES - headerBytes) ?: return
            headerBytes += line.length + 2
            if (headerBytes > MAX_HEADER_BYTES) return writeHttp(socket, 431, "text/plain", ByteArray(0))
            if (line.isEmpty()) break
            val split = line.indexOf(':')
            if (split > 0) headers[line.substring(0, split).trim().lowercase()] = line.substring(split + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY_BYTES) return writeHttp(socket, 413, "text/plain", ByteArray(0))
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(body, read, length - read)
            if (count < 0) return
            read += count
        }
        val request = HttpRequest(requestParts[0], requestParts[1].substringBefore('?'), body)
        val response = try {
            route(request, socket.inetAddress)
        } catch (_: IllegalArgumentException) {
            HttpResponse(400, "text/plain", ByteArray(0))
        } catch (_: Exception) {
            HttpResponse(500, "text/plain", ByteArray(0))
        }
        writeHttp(socket, response.status, response.type, response.body, response.extraHeaders)
    }

    private data class HttpResponse(
        val status: Int,
        val type: String,
        val body: ByteArray,
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    private fun route(request: HttpRequest, remoteAddress: InetAddress): HttpResponse {
        if (request.method == "GET" && request.path == "/get_grid_info") {
            return HttpResponse(
                200,
                "application/xml",
                """<?xml version="1.0"?><gridinfo><gridnick>linkpointlocal</gridnick><gridname>$REGION_NAME</gridname><login>http://$advertisedHost:${endpoint.httpPort}/login</login><welcome></welcome><economy></economy><help></help><register></register></gridinfo>"""
                    .toByteArray(Charsets.UTF_8),
            )
        }
        if (request.method == "GET" && request.path.startsWith("/map/")) {
            return serveMapTile(request.path.removePrefix("/map/"))
        }
        if (request.method != "POST") return HttpResponse(405, "text/plain", ByteArray(0))
        if (request.path == "/login") return login(request.body, remoteAddress)
        val token = request.path.substringAfterLast('/')
        val owner = capabilityOwners[token]
        return when {
            request.path.startsWith("/seed/") -> {
                if (owner == null) {
                    HttpResponse(403, "text/plain", ByteArray(0))
                } else {
                    xml(
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://$advertisedHost:${endpoint.httpPort}/eq/$token",
                                "FetchInventoryDescendents2" to "http://$advertisedHost:${endpoint.httpPort}/inv/$token",
                                "FetchInventory2" to "http://$advertisedHost:${endpoint.httpPort}/invitems/$token",
                                "FetchLibDescendents2" to "http://$advertisedHost:${endpoint.httpPort}/libinv/$token",
                                "FetchLib2" to "http://$advertisedHost:${endpoint.httpPort}/libitems/$token",
                            ),
                        ),
                    )
                }
            }

            request.path.startsWith("/eq/") -> {
                if (owner == null) {
                    HttpResponse(403, "text/plain", ByteArray(0))
                } else {
                    try {
                        Thread.sleep(EVENT_QUEUE_POLL_MS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return HttpResponse(499, "text/plain", ByteArray(0))
                    }
                    xml(Llsd.toXml(mapOf("id" to 1, "events" to emptyList<Any>())))
                }
            }

            request.path.startsWith("/inv/") || request.path.startsWith("/libinv/") -> {
                if (owner == null) {
                    HttpResponse(403, "text/plain", ByteArray(0))
                } else {
                    inventory(request.body, owner)
                }
            }

            request.path.startsWith("/invitems/") || request.path.startsWith("/libitems/") -> {
                if (owner == null) {
                    HttpResponse(403, "text/plain", ByteArray(0))
                } else {
                    inventoryItems(request.body, owner)
                }
            }

            else -> HttpResponse(404, "text/plain", ByteArray(0))
        }
    }

    private fun login(body: ByteArray, remoteAddress: InetAddress): HttpResponse {
        val remoteIp = remoteAddress.hostAddress ?: "unknown"
        if (inviteCode != null) {
            val retryAfterSeconds = remainingLockoutSeconds(remoteIp)
            if (retryAfterSeconds > 0L) {
                return HttpResponse(
                    status = 429,
                    type = "text/plain",
                    body = "Too many failed login attempts. Retry after cooldown.".toByteArray(Charsets.UTF_8),
                    extraHeaders = mapOf("Retry-After" to retryAfterSeconds.toString()),
                )
            }
        }
        val call = XmlRpc.parseMethodCall(String(body, Charsets.UTF_8))
        require(call.method == "login_to_simulator")
        val params = call.parameters.firstOrNull() as? Map<*, *> ?: throw IllegalArgumentException("Missing login fields")
        if (inviteCode != null) {
            val supplied = params["passwd"]?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            val expected = LoginClient.hashPassword(inviteCode).toByteArray(Charsets.UTF_8)
            if (!MessageDigest.isEqual(supplied, expected)) {
                recordLoginFailure(remoteIp)
                return xmlRpc(
                    XmlRpc.methodResponse(
                        mapOf(
                            "login" to "false",
                            "reason" to "key",
                            "message" to "The local region invite code is not correct.",
                        ),
                    ),
                )
            }
            loginFailures.remove(remoteIp)
        }
        val first = normalizeName(params["first"]?.toString(), "Resident")
        val last = normalizeName(params["last"]?.toString(), "Visitor")
        val user = account(first, last)
        val customHash = user.passwordHash
        if (customHash != null) {
            val supplied = params["passwd"]?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            val expected = customHash.toByteArray(Charsets.UTF_8)
            if (!MessageDigest.isEqual(supplied, expected)) {
                recordLoginFailure(remoteIp)
                return xmlRpc(
                    XmlRpc.methodResponse(
                        mapOf(
                            "login" to "false",
                            "reason" to "key",
                            "message" to "The local account password is not correct.",
                        ),
                    ),
                )
            }
        }
        persistAccounts()
        peerByAgent.remove(user.id)?.let { old ->
            peerByCircuit.remove(old.circuitCode, old)
            capabilityOwners.remove(old.capabilityToken)
            updatePhysicsSchedule()
        }
        peerByCircuit.entries.removeIf { (_, old) ->
            if (old.account.id == user.id) {
                capabilityOwners.remove(old.capabilityToken)
                true
            } else {
                false
            }
        }
        val session = UUID.randomUUID()
        val capabilityToken = UUID.randomUUID().toString().replace("-", "")
        capabilityOwners[capabilityToken] = user
        var code = java.security.SecureRandom().nextInt().let { if (it == 0) 1 else it }
        while (peerByCircuit.containsKey(code)) code++
        val peer = Peer(user, session, code, capabilityToken, InetSocketAddress(remoteAddress, 0))
        peerByCircuit[code] = peer
        val response = linkedMapOf<String, Any?>(
            "login" to "true",
            "agent_id" to user.id.toString(),
            "session_id" to session.toString(),
            "secure_session_id" to UUID.randomUUID().toString(),
            "circuit_code" to code,
            "sim_ip" to advertisedHost,
            "sim_port" to endpoint.udpPort,
            "seed_capability" to "http://$advertisedHost:${endpoint.httpPort}/seed/$capabilityToken",
            "first_name" to first,
            "last_name" to last,
            "region_x" to REGION_X * 256,
            "region_y" to REGION_Y * 256,
            "map-server-url" to "http://$advertisedHost:${endpoint.httpPort}/map",
            "message" to "Welcome to Linkpoint Local Region",
            "inventory-root" to listOf(mapOf("folder_id" to user.root.toString())),
            "inventory-skeleton" to inventorySkeleton(user.inventory),
            "inventory-lib-root" to listOf(mapOf("folder_id" to LIBRARY_ROOT_ID.toString())),
            "inventory-lib-owner" to listOf(mapOf("agent_id" to LIBRARY_OWNER_ID.toString())),
            "inventory-skel-lib" to inventorySkeleton(libraryInventory),
            "buddy-list" to emptyList<Any>(),
        )
        return xmlRpc(XmlRpc.methodResponse(response))
    }

    private fun inventory(body: ByteArray, owner: Account): HttpResponse {
        val request = Llsd.parseXml(body) as? Map<*, *> ?: throw IllegalArgumentException("Missing inventory request")
        val folders = request["folders"] as? List<*> ?: emptyList<Any>()
        val responseFolders = folders.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val id = map["folder_id"] as? UUID ?: return@mapNotNull null
            val requestedOwnerId = map["owner_id"] as? UUID
            val isLibraryRequest = requestedOwnerId == LIBRARY_OWNER_ID
            val inv = if (isLibraryRequest) libraryInventory else owner.inventory
            val effectiveOwnerId = if (isLibraryRequest) LIBRARY_OWNER_ID else owner.id
            synchronized(inv.lock) {
                val folderRecord = inv.folders[id] ?: return@synchronized null
                val categories = inv.folders.values
                    .filter { it.parentId == id }
                    .map { child ->
                        mapOf(
                            "category_id" to child.id,
                            "parent_id" to id,
                            "name" to child.name,
                            "type_default" to child.typeDefault,
                            "version" to child.version,
                        )
                    }
                val items = inv.items.values
                    .filter { it.parentId == id }
                    .map { item ->
                        mapOf(
                            "item_id" to item.id,
                            "parent_id" to item.parentId,
                            "name" to item.name,
                            "type" to item.assetType,
                            "inv_type" to item.invType,
                            "desc" to item.description,
                            "asset_id" to (item.assetId ?: Messages.NULL_UUID),
                            "owner_id" to item.ownerId,
                        )
                    }
                mapOf(
                    "folder_id" to id,
                    "owner_id" to effectiveOwnerId,
                    "version" to folderRecord.version,
                    "descendents" to categories.size + items.size,
                    "categories" to categories,
                    "items" to items,
                )
            }
        }
        return xml(Llsd.toXml(mapOf("folders" to responseFolders)))
    }

    private fun inventoryItems(body: ByteArray, owner: Account): HttpResponse {
        val request = Llsd.parseXml(body) as? Map<*, *> ?: throw IllegalArgumentException("Missing inventory items request")
        val requestedItems = request["items"] as? List<*> ?: emptyList<Any>()
        val responseItems = requestedItems.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val id = map["item_id"] as? UUID ?: return@mapNotNull null
            val requestedOwnerId = map["owner_id"] as? UUID
            val inv = if (requestedOwnerId == LIBRARY_OWNER_ID) libraryInventory else owner.inventory
            synchronized(inv.lock) {
                val item = inv.items[id] ?: return@synchronized null
                mapOf(
                    "item_id" to item.id,
                    "parent_id" to item.parentId,
                    "name" to item.name,
                    "type" to item.assetType,
                    "inv_type" to item.invType,
                    "desc" to item.description,
                    "asset_id" to (item.assetId ?: Messages.NULL_UUID),
                    "owner_id" to item.ownerId,
                )
            }
        }
        return xml(Llsd.toXml(mapOf("items" to responseItems)))
    }

    private fun inventorySkeleton(inv: AccountInventory): List<Map<String, Any>> = synchronized(inv.lock) {
        inv.folders.values.map { f ->
            folder(f.id, f.parentId ?: UUID(0, 0), f.name, f.typeDefault, f.version)
        }
    }

    private fun folder(id: UUID, parent: UUID, name: String, type: Int, version: Int = 1) = mapOf("folder_id" to id.toString(), "parent_id" to parent.toString(), "name" to name, "type_default" to type, "version" to version)

    private fun normalizeName(input: String?, fallback: String): String {
        val cleaned = input.orEmpty().trim().replace(Regex("[^A-Za-z0-9' -]"), "").trim().take(31)
        return cleaned.ifBlank { fallback }
    }

    private fun xml(text: String) = HttpResponse(200, "application/llsd+xml", text.toByteArray(Charsets.UTF_8))
    private fun xmlRpc(text: String) = HttpResponse(200, "text/xml", text.toByteArray(Charsets.UTF_8))

    private fun readLine(input: BufferedInputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        while (out.size() <= maxBytes) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val size = if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, size, Charsets.ISO_8859_1)
            }
            out.write(b)
        }
        throw IllegalArgumentException("HTTP header too large")
    }

    private fun remainingLockoutSeconds(remoteIp: String): Long {
        val bucket = loginFailures[remoteIp] ?: return 0L
        val now = clock()
        if (bucket.blockedUntilMs > now) {
            return ((bucket.blockedUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
        }
        if (bucket.blockedUntilMs in 1..now) {
            loginFailures.remove(remoteIp, bucket)
        }
        return 0L
    }

    private fun recordLoginFailure(remoteIp: String) {
        val now = clock()
        evictLoginFailuresIfNeeded(now, remoteIp)
        loginFailures.compute(remoteIp) { _, prev ->
            val priorFailures = if (prev == null || prev.blockedUntilMs in 1..now) 0 else prev.failures
            val count = priorFailures + 1
            val blockedUntil = if (count >= MAX_LOGIN_FAILURES) now + LOGIN_LOCKOUT_MS else 0L
            AuthFailureBucket(
                failures = count,
                blockedUntilMs = blockedUntil,
                lastFailureAtMs = now,
            )
        }
    }

    private fun evictLoginFailuresIfNeeded(now: Long, incomingIp: String) {
        if (loginFailures.size < MAX_TRACKED_AUTH_IPS) return
        loginFailures.entries.removeIf { (_, bucket) ->
            bucket.blockedUntilMs in 1..now ||
                (bucket.blockedUntilMs == 0L && now - bucket.lastFailureAtMs >= LOGIN_LOCKOUT_MS)
        }
        if (loginFailures.size >= MAX_TRACKED_AUTH_IPS && !loginFailures.containsKey(incomingIp)) {
            val excess = loginFailures.size - MAX_TRACKED_AUTH_IPS + 1
            loginFailures.entries
                .sortedBy { it.value.lastFailureAtMs }
                .take(excess)
                .forEach { (ip, bucket) -> loginFailures.remove(ip, bucket) }
        }
    }

    private fun writeHttp(
        socket: Socket,
        status: Int,
        type: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            503 -> "Service Unavailable"
            else -> "Internal Server Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $type\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            for ((name, value) in extraHeaders) {
                append("$name: $value\r\n")
            }
            append("\r\n")
        }
        socket.getOutputStream().apply {
            write(headers.toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    private fun serveUdp() {
        val packetBuffer = ByteArray(65_507)
        while (running) {
            val datagram = DatagramPacket(packetBuffer, packetBuffer.size)
            try {
                udp?.receive(datagram) ?: return
                lastActivityAtMs = clock()
                val packet = try {
                    PacketCodec.decode(datagram.data, datagram.length)
                } catch (_: IllegalArgumentException) {
                    continue
                }
                try {
                    handlePacket(packet.messageId, packet.body, packet.sequence, packet.reliable, datagram.socketAddress as InetSocketAddress)
                } catch (_: IllegalArgumentException) {
                    continue
                }
            } catch (_: SocketException) {
                if (running) close()
                return
            } catch (_: java.io.IOException) {
                if (running) close()
                return
            }
        }
    }

    private fun verifiedPeer(
        remote: InetSocketAddress,
        agent: UUID,
        session: UUID,
        circuitCode: Int? = null,
    ): Peer? = peerByAgent[agent]?.takeIf {
        it.session == session &&
            (circuitCode == null || it.circuitCode == circuitCode) &&
            it.remote.port != 0 &&
            it.remote.address == remote.address &&
            it.remote.port == remote.port
    }

    private fun handlePacket(id: Int, body: ByteArray, packetSequence: Int, reliable: Boolean, remote: InetSocketAddress) {
        val peer = when (id) {
            Msg.UseCircuitCode -> {
                val r = WireReader(body)
                val code = r.u32().toInt()
                val session = r.uuid()
                val agent = r.uuid()
                peerByCircuit[code]?.takeIf {
                    it.account.id == agent &&
                        it.session == session &&
                        it.remote.address == remote.address &&
                        (it.remote.port == 0 || it.remote.port == remote.port)
                }?.let { existing ->
                    if (existing.remote.port == 0) {
                        existing.remote = remote
                        peerByCircuit[code] = existing
                        peerByAgent[agent] = existing
                        updatePhysicsSchedule()
                    }
                    existing
                }
            }

            Msg.CompleteAgentMovement -> {
                val r = WireReader(body)
                val agent = r.uuid()
                val session = r.uuid()
                val code = r.u32().toInt()
                verifiedPeer(remote, agent, session, code)
            }

            Msg.RegionHandshakeReply,
            Msg.ChatFromViewer,
            Msg.AgentUpdate,
            Msg.SetAlwaysRun,
            Msg.AgentRequestSit,
            Msg.AgentSit,
            Msg.MapBlockRequest,
            Msg.MapNameRequest,
            Msg.MapItemRequest,
            Msg.TeleportLocationRequest,
            Msg.TeleportLandmarkRequest,
            Msg.CreateInventoryFolder,
            Msg.UpdateInventoryFolder,
            Msg.MoveInventoryFolder,
            Msg.RemoveInventoryFolder,
            Msg.PurgeInventoryDescendents,
            Msg.MoveInventoryItem,
            Msg.CopyInventoryItem,
            Msg.RemoveInventoryItem,
            Msg.LinkInventoryItem,
            Msg.FetchInventoryDescendents,
            Msg.LogoutRequest,
            -> {
                if (body.size < 32) {
                    null
                } else {
                    val r = WireReader(body)
                    val agent = r.uuid()
                    val session = r.uuid()
                    verifiedPeer(remote, agent, session)
                }
            }

            Msg.StartPingCheck -> peerByAgent.values.firstOrNull {
                it.remote.port != 0 && it.remote.address == remote.address && it.remote.port == remote.port
            }

            else -> null
        } ?: return

        if (reliable) send(peer, Outgoing(Msg.PacketAck, WireWriter().u8(1).u32(packetSequence.toLong() and 0xFFFFFFFFL).toByteArray(), false))
        when (id) {
            Msg.CompleteAgentMovement -> {
                val state = synchronized(peer) {
                    if (!peer.movementCompleted) {
                        val spawn = defaultSpawnState()
                        peer.movementCompleted = true
                        peer.physics = spawn
                        peer.input = LocalSimPhysics.AvatarControlInput()
                        peer.pendingSitTargetId = null
                        peer.hasPacketYaw = false
                        spawn
                    } else {
                        peer.physics
                    }
                }
                sendInitialRegion(peer, state)
                val selfUpdate = avatarUpdate(peer, state)
                val selfAnim = avatarAnimation(peer.account.id, animationsFor(state))
                send(peer, selfAnim)
                peerByAgent.values.filter { it.account.id != peer.account.id }.forEach { visitor ->
                    val visitorState = synchronized(visitor) { visitor.physics }
                    send(visitor, selfUpdate)
                    send(visitor, selfAnim)
                    send(peer, avatarUpdate(visitor, visitorState))
                    send(peer, avatarAnimation(visitor.account.id, animationsFor(visitorState)))
                }
                // Stream terrain patches after handshake, avatar, and visitor animation packets so a burst
                // of 256 unreliable LayerData datagrams cannot overflow the client's UDP receive buffer
                // and drop critical initial visitor state.
                sendInitialTerrain(peer)
            }

            Msg.RegionHandshakeReply -> Unit

            Msg.ChatFromViewer -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val text = r.str2().take(1024)
                r.u8()
                r.s32()
                val pos = synchronized(peer) { peer.physics }
                val message = Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter().str1(peer.account.first).uuid(peer.account.id).uuid(peer.account.id)
                        .u8(1).u8(1).u8(1).vec3(pos.x, pos.y, pos.z).str2(text).toByteArray(),
                    false,
                )
                peerByAgent.values.forEach { send(it, message) }
            }

            Msg.AgentUpdate -> latchAgentUpdate(peer, body)

            Msg.StartPingCheck -> if (body.isNotEmpty()) send(peer, Messages.completePingCheck(body[0].toInt() and 0xFF))

            Msg.SetAlwaysRun -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val alwaysRun = r.bool()
                synchronized(peer) {
                    peer.input = peer.input.copy(alwaysRun = alwaysRun)
                }
            }

            Msg.AgentRequestSit -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val targetId = r.uuid()
                val off = r.vec3()
                val prim = resolveSitTarget(targetId)
                synchronized(peer) {
                    if (prim != null) {
                        peer.pendingSitTargetId = targetId
                        peer.pendingSitOffsetX = off[0]
                        peer.pendingSitOffsetY = off[1]
                        peer.pendingSitOffsetZ = off[2]
                    } else {
                        peer.pendingSitTargetId = null
                    }
                }
                send(peer, avatarSitResponse(prim, targetId, off[0], off[1], off[2]))
            }

            Msg.AgentSit -> {
                val seatedState = synchronized(peer) {
                    val prim = resolveSitTarget(peer.pendingSitTargetId) ?: return@synchronized null
                    val next = LocalSimPhysics.sitOnPrim(
                        state = peer.physics,
                        prim = prim,
                        offsetX = peer.pendingSitOffsetX,
                        offsetY = peer.pendingSitOffsetY,
                        offsetZ = peer.pendingSitOffsetZ,
                    )
                    peer.physics = next
                    peer.yawDirty = false
                    peer.input = peer.input.copy(controlFlags = 0L)
                    next
                } ?: return
                val update = avatarUpdate(peer, seatedState)
                val sitAnim = avatarAnimation(peer.account.id, listOf(AvatarAnimations.PRIM_SIT_ID))
                peerByAgent.values.forEach { recipient ->
                    send(recipient, update)
                    send(recipient, sitAnim)
                }
            }

            Msg.MapBlockRequest -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val flags = r.u32()
                r.u32()
                r.bool()
                val minX = r.u16()
                val maxX = r.u16()
                val minY = r.u16()
                val maxY = r.u16()
                val includeLocal = REGION_X in minX..maxX && REGION_Y in minY..maxY
                sendMapBlockReply(peer, flags, includeLocal)
            }

            Msg.MapNameRequest -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val flags = r.u32()
                r.u32()
                r.bool()
                val query = r.str1().trim()
                val matches = query.isNotEmpty() && REGION_NAME.contains(query, ignoreCase = true)
                sendMapBlockReply(peer, flags, matches, sendNotFoundSentinel = !matches)
            }

            Msg.MapItemRequest -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val flags = r.u32()
                r.u32()
                r.bool()
                val itemType = r.u32().toInt()
                val requestedHandle = r.u64()
                sendMapItemReply(peer, flags, itemType, requestedHandle)
            }

            Msg.TeleportLocationRequest -> handleTeleportLocationRequest(peer, body)

            Msg.TeleportLandmarkRequest -> handleTeleportLandmarkRequest(peer, body)

            Msg.CreateInventoryFolder -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid() // AgentID, SessionID
                val folderId = r.uuid()
                val parentId = r.uuid()
                val type = r.s8()
                val name = r.str1()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    inv.folders[folderId] = InventoryFolder(folderId, parentId, name, type, 1)
                }
            }

            Msg.UpdateInventoryFolder -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val count = r.u8()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    repeat(count) {
                        val folderId = r.uuid()
                        val parentId = r.uuid()
                        val type = r.s8()
                        val name = r.str1()
                        val prior = inv.folders[folderId]
                        inv.folders[folderId] = InventoryFolder(
                            id = folderId,
                            parentId = parentId,
                            name = name,
                            typeDefault = type,
                            version = (prior?.version ?: 0) + 1,
                        )
                    }
                }
            }

            Msg.MoveInventoryFolder -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                r.bool() // Stamp
                val count = r.u8()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    repeat(count) {
                        val folderId = r.uuid()
                        val newParentId = r.uuid()
                        val prior = inv.folders[folderId]
                        if (prior != null) {
                            inv.folders[folderId] = prior.copy(parentId = newParentId, version = prior.version + 1)
                        }
                    }
                }
            }

            Msg.RemoveInventoryFolder -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val count = r.u8()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    repeat(count) {
                        val folderId = r.uuid()
                        if (folderId != peer.account.root) {
                            val removed = inv.subtreeIds(folderId)
                            removed.forEach { inv.folders.remove(it) }
                            inv.items.entries.removeIf { it.value.parentId in removed }
                        }
                    }
                }
            }

            Msg.PurgeInventoryDescendents -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val folderId = r.uuid()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    val subtree = inv.subtreeIds(folderId)
                    val descendants = subtree - folderId
                    descendants.forEach { inv.folders.remove(it) }
                    inv.items.entries.removeIf { it.value.parentId in subtree }
                }
            }

            Msg.MoveInventoryItem -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                r.bool() // Stamp
                val count = r.u8()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    repeat(count) {
                        val itemId = r.uuid()
                        val newFolderId = r.uuid()
                        val newName = r.str1()
                        val existing = inv.items[itemId]
                        if (existing != null) {
                            inv.items[itemId] = existing.copy(
                                parentId = newFolderId,
                                name = newName.ifBlank { existing.name },
                            )
                        }
                    }
                }
            }

            Msg.CopyInventoryItem -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val count = r.u8()
                val inv = peer.account.inventory
                repeat(count) {
                    r.u32() // CallbackID
                    val oldAgentId = r.uuid() // OldAgentID
                    val oldItemId = r.uuid()
                    val newFolderId = r.uuid()
                    val newName = r.str1()
                    val existing = if (oldAgentId == LIBRARY_OWNER_ID) {
                        synchronized(libraryInventory.lock) { libraryInventory.items[oldItemId] }
                    } else {
                        synchronized(inv.lock) { inv.items[oldItemId] }
                    }
                    if (existing != null) {
                        val copiedId = UUID.randomUUID()
                        synchronized(inv.lock) {
                            inv.items[copiedId] = existing.copy(
                                id = copiedId,
                                parentId = newFolderId,
                                name = newName.ifBlank { existing.name },
                                ownerId = peer.account.id,
                            )
                        }
                    }
                }
            }

            Msg.RemoveInventoryItem -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val count = r.u8()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    repeat(count) {
                        val itemId = r.uuid()
                        inv.items.remove(itemId)
                    }
                }
            }

            Msg.LinkInventoryItem -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                r.u32() // CallbackID
                val folderId = r.uuid()
                r.uuid() // TransactionID
                val oldItemId = r.uuid()
                val assetType = r.s8()
                val invType = r.s8()
                val name = r.str1()
                val desc = r.str1()
                val inv = peer.account.inventory
                synchronized(inv.lock) {
                    val linkId = UUID.randomUUID()
                    inv.items[linkId] = InventoryItem(
                        id = linkId,
                        parentId = folderId,
                        name = name,
                        assetType = assetType,
                        invType = invType,
                        description = desc,
                        assetId = oldItemId,
                        ownerId = peer.account.id,
                        creatorId = peer.account.id,
                    )
                }
            }

            Msg.FetchInventoryDescendents -> {
                val r = WireReader(body)
                r.uuid()
                r.uuid()
                val folderId = r.uuid()
                val ownerId = r.uuid()
                r.s32() // SortOrder
                val fetchFolders = r.bool()
                val fetchItems = r.bool()
                val inv = if (ownerId == LIBRARY_OWNER_ID) libraryInventory else peer.account.inventory
                val (version, childFolders, childItems) = synchronized(inv.lock) {
                    val folder = inv.folders[folderId]
                    val fList = if (fetchFolders && folder != null) {
                        inv.folders.values.filter { it.parentId == folderId }
                    } else {
                        emptyList()
                    }
                    val iList = if (fetchItems && folder != null) {
                        inv.items.values.filter { it.parentId == folderId }
                    } else {
                        emptyList()
                    }
                    Triple(folder?.version ?: 1, fList, iList)
                }
                send(
                    peer,
                    Messages.inventoryDescendents(
                        folderId = folderId,
                        ownerId = ownerId,
                        version = version,
                        descendents = childFolders.size + childItems.size,
                        folders = childFolders,
                        items = childItems,
                    ),
                )
            }

            Msg.LogoutRequest -> {
                peerByAgent.remove(peer.account.id)
                peerByCircuit.remove(peer.circuitCode)
                capabilityOwners.remove(peer.capabilityToken)
                updatePhysicsSchedule()
                send(peer, Outgoing(Msg.LogoutReply, WireWriter().uuid(peer.account.id).uuid(peer.session).u8(1).uuid(UUID(0, 0)).toByteArray(), true))
            }
        }
    }

    private fun latchAgentUpdate(peer: Peer, body: ByteArray) {
        val r = WireReader(body)
        r.uuid()
        r.uuid()
        val bodyRot = r.vec3()
        r.bytes(12) // head rotation
        r.u8()
        r.vec3()
        r.vec3()
        r.vec3()
        r.vec3()
        r.f32()
        val controls = r.u32()
        val qx = bodyRot[0]
        val qy = bodyRot[1]
        val qz = bodyRot[2]
        val qw = sqrt((1f - qx * qx - qy * qy - qz * qz).coerceAtLeast(0f))
        val packetYaw = Messages.wrapAngle(2f * atan2(qz, qw))
        val turning = (controls and (AgentControl.TURN_LEFT or AgentControl.TURN_RIGHT or AgentControl.YAW_POS or AgentControl.YAW_NEG)) != 0L

        synchronized(peer) {
            if (!turning && (!peer.hasPacketYaw || abs(Messages.wrapAngle(packetYaw - peer.lastPacketYaw)) > 1e-4f)) {
                if (abs(Messages.wrapAngle(packetYaw - peer.physics.yaw)) > 1e-4f) {
                    peer.yawDirty = true
                }
                peer.physics = peer.physics.copy(yaw = packetYaw)
                peer.lastPacketYaw = packetYaw
                peer.hasPacketYaw = true
            }
            // Preserve one-shot SIT_ON_GROUND / STAND_UP bits until the next physics tick consumes them.
            val pendingOneShots = peer.input.controlFlags and (AgentControl.STAND_UP or AgentControl.SIT_ON_GROUND)
            peer.input = peer.input.copy(controlFlags = controls or pendingOneShots)
        }
    }

    private fun updatePhysicsSchedule() {
        synchronized(physicsLock) {
            val scheduler = physicsScheduler
            if (!running || scheduler == null || scheduler.isShutdown) {
                val _ = physicsTask?.cancel(false)
                physicsTask = null
                return
            }
            if (peerByAgent.isEmpty()) {
                val _ = physicsTask?.cancel(false)
                physicsTask = null
            } else if (physicsTask == null || physicsTask?.isCancelled == true || physicsTask?.isDone == true) {
                physicsTask = try {
                    scheduler.scheduleAtFixedRate(
                        ::tickPhysics,
                        LocalSimPhysics.TICK_INTERVAL_MS,
                        LocalSimPhysics.TICK_INTERVAL_MS,
                        TimeUnit.MILLISECONDS,
                    )
                } catch (_: RejectedExecutionException) {
                    null
                }
            }
        }
    }

    private fun tickPhysics() {
        if (!running) return
        val peers = peerByAgent.values.toList()
        if (peers.isEmpty()) {
            updatePhysicsSchedule()
            return
        }
        val colliders = sceneColliders
        for (peer in peers) {
            var broadcastState: LocalSimPhysics.AvatarPhysicsState? = null
            var animsChangedTo: List<UUID>? = null
            synchronized(peer) {
                val prev = peer.physics
                val dirty = peer.yawDirty
                peer.yawDirty = false
                val next = LocalSimPhysics.step(
                    state = prev,
                    input = peer.input,
                    colliders = colliders,
                    terrainHeight = TERRAIN_HEIGHT,
                    dt = LocalSimPhysics.FIXED_DT,
                )
                // Consume one-shot control flags after the tick processes them.
                val oneShotMask = AgentControl.STAND_UP or AgentControl.SIT_ON_GROUND
                if ((peer.input.controlFlags and oneShotMask) != 0L) {
                    peer.input = peer.input.copy(controlFlags = peer.input.controlFlags and oneShotMask.inv())
                    if (next.seatedOnLocalId == 0L) {
                        peer.pendingSitTargetId = null
                    }
                }
                peer.physics = next
                val prevAnims = animationsFor(prev)
                val nextAnims = animationsFor(next)
                if (nextAnims != prevAnims) {
                    animsChangedTo = nextAnims
                }
                val moving = next.vx != 0f || next.vy != 0f || next.vz != 0f || next.angularVelZ != 0f
                if (next != prev || moving || dirty) {
                    broadcastState = next
                }
            }
            val snapshot = broadcastState
            if (snapshot != null) {
                val update = avatarUpdate(peer, snapshot)
                for (recipient in peers) {
                    send(recipient, update)
                }
            }
            val anims = animsChangedTo
            if (anims != null) {
                val animUpdate = avatarAnimation(peer.account.id, anims)
                for (recipient in peers) {
                    send(recipient, animUpdate)
                }
            }
        }
        val now = clock()
        if (peers.isNotEmpty() && now - lastSimStatsSentAtMs >= SimStatId.MIN_TELEMETRY_INTERVAL_MS) {
            lastSimStatsSentAtMs = now
            val statsMsg = Messages.simStats(
                regionX = REGION_X.toLong(),
                regionY = REGION_Y.toLong(),
                objectCapacity = 15_000L,
                stats = mapOf(
                    SimStatId.TIME_DILATION to 1.0f,
                    SimStatId.SIM_FPS to 45.0f,
                    SimStatId.PHYSICS_FPS to (1f / LocalSimPhysics.FIXED_DT),
                    SimStatId.AGENTS to peers.size.toFloat(),
                    SimStatId.ACTIVE_SCRIPTS to 0f,
                ),
            )
            for (recipient in peers) {
                send(recipient, statsMsg)
            }
        }
    }

    private fun sendInitialRegion(peer: Peer, spawn: LocalSimPhysics.AvatarPhysicsState) {
        send(
            peer,
            Outgoing(
                Msg.AgentMovementComplete,
                WireWriter().uuid(peer.account.id).uuid(peer.session)
                    .vec3(spawn.x, spawn.y, spawn.z).vec3(1f, 0f, 0f)
                    .u64(LOCAL_REGION_HANDLE)
                    .u32(0).u16(0).toByteArray(),
                true,
            ),
        )
        val handshake = WireWriter().u32(0).u8(13).str1(REGION_NAME).uuid(REGION_ID).bool(false)
            .f32(WATER_HEIGHT).f32(1f).uuid(UUID(0, 0))
        repeat(4) { handshake.uuid(UUID(0, 0)) }
        repeat(4) { handshake.uuid(UUID(0, 0)) }
        repeat(4) { handshake.f32(TERRAIN_HEIGHT) }
        repeat(4) { handshake.f32(0f) }
        send(peer, Outgoing(Msg.RegionHandshake, handshake.toByteArray(), true))

        for (sceneObject in sceneObjects) send(peer, primitiveUpdate(sceneObject))
        send(peer, avatarUpdate(peer, spawn))
    }

    private fun sendInitialTerrain(peer: Peer) {
        for (py in 0 until 16) {
            for (px in 0 until 16) {
                val heights = FloatArray(256) { TERRAIN_HEIGHT }
                send(
                    peer,
                    Outgoing(
                        Msg.LayerData,
                        WireWriter().u8(TerrainDecoder.LAYER_LAND).bin2(FlatTerrainEncoder.layer(px, py, heights)).toByteArray(),
                        false,
                    ),
                )
            }
        }
    }

    private fun primitiveUpdate(obj: LocalScenePrim): Outgoing {
        val q = intArrayOf(0, 0, 100, 100, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val body = WireWriter().u64(0).u16(0).u8(1)
            .u32(obj.localId).u8(0).uuid(UUID(0x1234, obj.localId)).u32(0).u8(9).u8(0).u8(0)
            .vec3(obj.sx, obj.sy, obj.sz)
            .bin1(WireWriter().vec3(obj.x, obj.y, obj.z).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).toByteArray())
            .u32(0).u32(0).u8(16).u8(1).u16(q[0]).u16(q[1])
            .u8(q[2]).u8(q[3])
        for (i in 4..12) body.u8(q[i])
        body.u16(q[13]).u16(q[14]).u16(q[15])
        body.bin2(ByteArray(0)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
            .str1("").bytes(ByteArray(4)).str1("").bin1(ByteArray(0)).bin1(byteArrayOf(0))
            .uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0)
            .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
        return Outgoing(Msg.ObjectUpdate, body.toByteArray(), false)
    }

    private fun avatarUpdate(peer: Peer, state: LocalSimPhysics.AvatarPhysicsState): Outgoing {
        val qz = sin(Messages.wrapAngle(state.yaw) / 2f)
        val accelZ = if (!state.grounded && !state.flying && !state.isSeated) -LocalSimPhysics.GRAVITY else 0f
        val posX = if (state.seatedOnLocalId != 0L) state.sitLocalX else state.x
        val posY = if (state.seatedOnLocalId != 0L) state.sitLocalY else state.y
        val posZ = if (state.seatedOnLocalId != 0L) state.sitLocalZ else state.z
        val supportHeight = if (state.supportHeight > 0f) state.supportHeight else TERRAIN_HEIGHT
        val body = WireWriter().u64(0).u16(0).u8(1)
            .u32(40 + (peer.account.id.leastSignificantBits and 0x7FFF)).u8(0).uuid(peer.account.id)
            .u32(0).u8(47).u8(0).u8(0).vec3(0.45f, 0.6f, 1.9f)
            .bin1(
                WireWriter().f32(0f).f32(0f).f32(1f).f32(-supportHeight)
                    .vec3(posX, posY, posZ)
                    .vec3(state.vx, state.vy, state.vz)
                    .vec3(0f, 0f, accelZ)
                    .vec3(0f, 0f, qz)
                    .vec3(0f, 0f, state.angularVelZ).toByteArray(),
            )
            .u32(state.seatedOnLocalId).u32(0)
            .u8(16).u8(1).u16(0).u16(0).u8(100).u8(100)
        repeat(9) { body.u8(0) }
        body.u16(0).u16(0).u16(0).bin2(ByteArray(0)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
            .str1("").bytes(ByteArray(4)).str1("").bin1(ByteArray(0)).bin1(byteArrayOf(0))
            .uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0)
            .vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
        return Outgoing(Msg.ObjectUpdate, body.toByteArray(), false)
    }

    private fun resolveSitTarget(targetId: UUID?): LocalSimPhysics.PrimCollider? {
        if (targetId == null || targetId == Messages.NULL_UUID) return null
        return sceneColliders.firstOrNull { UUID(0x1234, it.localId) == targetId }
    }

    private fun avatarSitResponse(
        prim: LocalSimPhysics.PrimCollider?,
        targetId: UUID,
        offsetX: Float,
        offsetY: Float,
        offsetZ: Float,
    ): Outgoing {
        val responseTarget = if (prim != null) targetId else Messages.NULL_UUID
        val hasCustomOffset = prim != null && (offsetX != 0f || offsetY != 0f || offsetZ != 0f)
        val sitX = if (hasCustomOffset) offsetX else 0f
        val sitY = if (hasCustomOffset) offsetY else 0f
        val sitZ = when {
            prim == null -> 0f
            hasCustomOffset -> offsetZ
            else -> LocalSimPhysics.defaultSitOffsetZ(prim)
        }
        val body = WireWriter()
            .uuid(responseTarget)
            .bool(false) // AutoPilot
            .vec3(sitX, sitY, sitZ) // SitPosition
            .vec3(0f, 0f, 0f) // SitRotation (packed identity quaternion)
            .vec3(0f, 0f, 0f) // CameraEyeOffset
            .vec3(0f, 0f, 0f) // CameraAtOffset
            .bool(false) // ForceMouselook
            .toByteArray()
        return Outgoing(Msg.AvatarSitResponse, body, true)
    }

    private fun avatarAnimation(avatarId: UUID, animations: List<UUID>): Outgoing {
        val body = WireWriter().uuid(avatarId).u8(animations.size)
        for ((index, animId) in animations.withIndex()) {
            body.uuid(animId).s32(index + 1)
        }
        return Outgoing(Msg.AvatarAnimation, body.toByteArray(), true)
    }

    private fun send(peer: Peer, message: Outgoing) {
        if (!running) return
        val bytes = PacketCodec.encode(
            sequence.incrementAndGet(),
            if (message.reliable) PacketFlags.RELIABLE else 0,
            message.id,
            message.body,
        )
        try {
            udp?.send(DatagramPacket(bytes, bytes.size, peer.remote))
        } catch (_: java.io.IOException) {
            peerByAgent.remove(peer.account.id)
            updatePhysicsSchedule()
        }
    }

    private fun sendMapBlockReply(
        peer: Peer,
        flags: Long,
        includeLocal: Boolean,
        sendNotFoundSentinel: Boolean = false,
    ) {
        val w = WireWriter().uuid(peer.account.id).u32(flags)
        when {
            includeLocal -> {
                w.u8(1)
                    .u16(REGION_X)
                    .u16(REGION_Y)
                    .str1(REGION_NAME)
                    .u8(13) // General
                    .u32(0)
                    .u8(WATER_HEIGHT.toInt())
                    .u8(peerByAgent.size.coerceAtMost(255))
                    .uuid(UUID(0, 0))
            }

            sendNotFoundSentinel -> {
                w.u8(1)
                    .u16(0)
                    .u16(0)
                    .str1("")
                    .u8(255)
                    .u32(0)
                    .u8(0)
                    .u8(0)
                    .uuid(UUID(0, 0))
            }

            else -> w.u8(0)
        }
        send(peer, Outgoing(Msg.MapBlockReply, w.toByteArray(), true))
    }

    private fun sendMapItemReply(
        peer: Peer,
        flags: Long,
        itemType: Int,
        requestedHandle: Long,
    ) {
        val w = WireWriter()
            .uuid(peer.account.id)
            .u32(flags)
            .u32(itemType.toLong() and 0xFFFFFFFFL)
        if (requestedHandle != LOCAL_REGION_HANDLE) {
            w.u8(0)
            send(peer, Outgoing(Msg.MapItemReply, w.toByteArray(), true))
            return
        }
        val baseGlobalX = REGION_X.toLong() * 256L
        val baseGlobalY = REGION_Y.toLong() * 256L
        when (itemType) {
            app.linkpoint.core.net.MapItemType.AGENT_LOCATIONS -> {
                val peers = peerByAgent.values.take(255)
                w.u8(peers.size)
                for (p in peers) {
                    val pos = synchronized(p) { p.physics }
                    val gx = baseGlobalX + pos.x.toLong().coerceIn(0L, 255L)
                    val gy = baseGlobalY + pos.y.toLong().coerceIn(0L, 255L)
                    w.u32(gx).u32(gy).uuid(p.account.id).s32(1).s32(0).str1("")
                }
            }

            app.linkpoint.core.net.MapItemType.INFOHUB -> {
                w.u8(1)
                w.u32(baseGlobalX + 128L)
                    .u32(baseGlobalY + 128L)
                    .uuid(UUID(0L, 1L))
                    .s32(0)
                    .s32(0)
                    .str1("$REGION_NAME Infohub")
            }

            app.linkpoint.core.net.MapItemType.LAND_FOR_SALE -> {
                w.u8(1)
                w.u32(baseGlobalX + 96L)
                    .u32(baseGlobalY + 160L)
                    .uuid(UUID(0L, 2L))
                    .s32(512)
                    .s32(1500)
                    .str1("$REGION_NAME Parcel for Sale")
            }

            else -> w.u8(0)
        }
        send(peer, Outgoing(Msg.MapItemReply, w.toByteArray(), true))
    }

    private fun handleTeleportLocationRequest(peer: Peer, body: ByteArray) {
        // AgentID (16) + SessionID (16) + RegionHandle (8) + Position (12) + LookAt (12) = 64 bytes
        if (body.size < 64) {
            sendTeleportFailed(peer, TeleportMessages.CODE_INVALID_TELEPORT)
            return
        }
        val r = WireReader(body)
        r.uuid()
        r.uuid()
        val regionHandle = r.u64()
        val position = r.vec3()
        val lookAt = r.vec3()
        if (position.any { !it.isFinite() } || lookAt.any { !it.isFinite() }) {
            sendTeleportFailed(peer, TeleportMessages.CODE_INVALID_TELEPORT)
            return
        }
        if (regionHandle != LOCAL_REGION_HANDLE) {
            sendTeleportFailed(peer, TeleportMessages.CODE_NO_HOST)
            return
        }
        teleportPeerLocally(peer, position[0], position[1], position[2], lookAt)
    }

    private fun handleTeleportLandmarkRequest(peer: Peer, body: ByteArray) {
        // AgentID (16) + SessionID (16) + LandmarkID (16) = 48 bytes
        if (body.size < 48) {
            sendTeleportFailed(peer, TeleportMessages.CODE_INVALID_TELEPORT)
            return
        }
        val r = WireReader(body)
        r.uuid()
        r.uuid()
        val landmarkId = r.uuid()
        if (landmarkId == Messages.NULL_UUID) {
            val spawn = defaultSpawnState()
            teleportPeerLocally(peer, spawn.x, spawn.y, spawn.z, floatArrayOf(1f, 0f, 0f))
        } else {
            sendTeleportFailed(peer, TeleportMessages.CODE_LANDMARK_NOT_FOUND)
        }
    }

    private fun resolveLandingPosition(
        reqX: Float,
        reqY: Float,
        reqZ: Float,
        colliders: List<LocalSimPhysics.PrimCollider>,
    ): FloatArray {
        val minZ = TERRAIN_HEIGHT + LocalSimPhysics.STANDING_HALF_HEIGHT
        val clampedX = reqX.coerceIn(LocalSimPhysics.REGION_MIN, LocalSimPhysics.REGION_MAX)
        val clampedY = reqY.coerceIn(LocalSimPhysics.REGION_MIN, LocalSimPhysics.REGION_MAX)
        val clampedZ = reqZ.coerceIn(minZ, LocalSimPhysics.MAX_ALTITUDE)
        if (!LocalSimPhysics.intersectsAnyCollider(clampedX, clampedY, clampedZ, LocalSimPhysics.STANDING_HALF_HEIGHT, colliders)) {
            return floatArrayOf(clampedX, clampedY, clampedZ)
        }

        val halfH = LocalSimPhysics.STANDING_HALF_HEIGHT
        val radius = LocalSimPhysics.AVATAR_RADIUS
        val clearance = 0.05f
        val blocking = colliders.firstOrNull { c ->
            (clampedX + radius) > c.minX &&
                (clampedX - radius) < c.maxX &&
                (clampedY + radius) > c.minY &&
                (clampedY - radius) < c.maxY &&
                (clampedZ + halfH) > c.minZ &&
                (clampedZ - halfH) < c.maxZ
        }
        if (blocking != null) {
            val candidates = listOf(
                floatArrayOf((blocking.minX - radius - clearance).coerceIn(LocalSimPhysics.REGION_MIN, LocalSimPhysics.REGION_MAX), clampedY, clampedZ),
                floatArrayOf((blocking.maxX + radius + clearance).coerceIn(LocalSimPhysics.REGION_MIN, LocalSimPhysics.REGION_MAX), clampedY, clampedZ),
                floatArrayOf(clampedX, (blocking.minY - radius - clearance).coerceIn(LocalSimPhysics.REGION_MIN, LocalSimPhysics.REGION_MAX), clampedZ),
                floatArrayOf(clampedX, (blocking.maxY + radius + clearance).coerceIn(LocalSimPhysics.REGION_MIN, LocalSimPhysics.REGION_MAX), clampedZ),
                floatArrayOf(clampedX, clampedY, (blocking.maxZ + halfH).coerceIn(minZ, LocalSimPhysics.MAX_ALTITUDE)),
            )
            val best = candidates
                .filter { !LocalSimPhysics.intersectsAnyCollider(it[0], it[1], it[2], halfH, colliders) }
                .minByOrNull { c ->
                    val dx = c[0] - clampedX
                    val dy = c[1] - clampedY
                    val dz = c[2] - clampedZ
                    dx * dx + dy * dy + dz * dz
                }
            if (best != null) return best
        }

        // Fallback for clustered colliders: rise above the highest horizontally overlapping collider.
        var highestTop = TERRAIN_HEIGHT
        for (c in colliders) {
            if ((clampedX + radius) > c.minX && (clampedX - radius) < c.maxX &&
                (clampedY + radius) > c.minY && (clampedY - radius) < c.maxY
            ) {
                highestTop = maxOf(highestTop, c.maxZ)
            }
        }
        val raisedZ = (highestTop + halfH).coerceIn(minZ, LocalSimPhysics.MAX_ALTITUDE)
        if (!LocalSimPhysics.intersectsAnyCollider(clampedX, clampedY, raisedZ, halfH, colliders)) {
            return floatArrayOf(clampedX, clampedY, raisedZ)
        }
        return floatArrayOf(SPAWN_X, SPAWN_Y, SPAWN_Z)
    }

    private fun teleportPeerLocally(
        peer: Peer,
        reqX: Float,
        reqY: Float,
        reqZ: Float,
        lookAt: FloatArray,
    ) {
        val colliders = sceneColliders
        val landing = resolveLandingPosition(reqX, reqY, reqZ, colliders)
        val x = landing[0]
        val y = landing[1]
        val z = landing[2]
        var supportHeight = TERRAIN_HEIGHT
        val feetZ = z - LocalSimPhysics.STANDING_HALF_HEIGHT
        for (c in colliders) {
            val overlapsHorizontal = (x + LocalSimPhysics.AVATAR_RADIUS) > c.minX &&
                (x - LocalSimPhysics.AVATAR_RADIUS) < c.maxX &&
                (y + LocalSimPhysics.AVATAR_RADIUS) > c.minY &&
                (y - LocalSimPhysics.AVATAR_RADIUS) < c.maxY
            if (overlapsHorizontal && feetZ >= c.maxZ - 0.05f) {
                supportHeight = maxOf(supportHeight, c.maxZ)
            }
        }
        val grounded = z <= supportHeight + LocalSimPhysics.STANDING_HALF_HEIGHT + 0.01f
        val lookHorizSq = lookAt[0] * lookAt[0] + lookAt[1] * lookAt[1]
        val parsedYaw = if (lookHorizSq > 1e-6f) Messages.wrapAngle(atan2(lookAt[1], lookAt[0])) else null

        val (arrivedState, sitAnimsChangedTo, resolvedLookAt) = synchronized(peer) {
            val prev = peer.physics
            val targetYaw = parsedYaw ?: prev.yaw
            val next = LocalSimPhysics.AvatarPhysicsState(
                x = x,
                y = y,
                z = z,
                vx = 0f,
                vy = 0f,
                vz = 0f,
                yaw = targetYaw,
                angularVelZ = 0f,
                flying = false,
                grounded = grounded,
                crouching = false,
                seatedOnLocalId = 0L,
                sittingOnGround = false,
                standX = x,
                standY = y,
                standZ = z,
                sitLocalX = 0f,
                sitLocalY = 0f,
                sitLocalZ = 0f,
                supportHeight = supportHeight,
            )
            peer.physics = next
            peer.input = peer.input.copy(controlFlags = 0L)
            peer.pendingSitTargetId = null
            peer.yawDirty = false
            peer.lastPacketYaw = targetYaw
            peer.hasPacketYaw = true
            val prevAnims = animationsFor(prev)
            val nextAnims = animationsFor(next)
            val animsChanged = if (nextAnims != prevAnims) nextAnims else null
            val outLookAt = if (parsedYaw != null) {
                lookAt
            } else {
                floatArrayOf(cos(targetYaw), sin(targetYaw), 0f)
            }
            Triple(next, animsChanged, outLookAt)
        }

        val update = avatarUpdate(peer, arrivedState)
        val animUpdate = sitAnimsChangedTo?.let { avatarAnimation(peer.account.id, it) }
        for (recipient in peerByAgent.values) {
            send(recipient, update)
            if (animUpdate != null) {
                send(recipient, animUpdate)
            }
        }
        send(
            peer,
            Outgoing(
                Msg.TeleportLocal,
                WireWriter()
                    .uuid(peer.account.id)
                    .u32(0L)
                    .vec3(arrivedState.x, arrivedState.y, arrivedState.z)
                    .vec3(resolvedLookAt[0], resolvedLookAt[1], resolvedLookAt[2])
                    .u32(0L)
                    .toByteArray(),
                true,
            ),
        )
    }

    private fun sendTeleportFailed(peer: Peer, reasonCode: String) {
        send(
            peer,
            Outgoing(
                Msg.TeleportFailed,
                WireWriter()
                    .uuid(peer.account.id)
                    .str1(reasonCode)
                    .u8(0)
                    .toByteArray(),
                true,
            ),
        )
    }

    private fun serveMapTile(filename: String): HttpResponse {
        val match = MAP_TILE_REGEX.matchEntire(filename) ?: return HttpResponse(404, "text/plain", ByteArray(0))
        val zoom = match.groupValues[1].toIntOrNull()?.coerceIn(1, 8) ?: return HttpResponse(404, "text/plain", ByteArray(0))
        val tileX = match.groupValues[2].toIntOrNull() ?: return HttpResponse(404, "text/plain", ByteArray(0))
        val tileY = match.groupValues[3].toIntOrNull() ?: return HttpResponse(404, "text/plain", ByteArray(0))
        val span = 1 shl (zoom - 1)
        val coversLocal = REGION_X in tileX until (tileX + span) && REGION_Y in tileY until (tileY + span)
        return if (coversLocal) {
            HttpResponse(200, "image/png", localMapTilePng)
        } else {
            HttpResponse(404, "text/plain", ByteArray(0))
        }
    }

    private fun generateTerrainMapTilePng(size: Int = 128): ByteArray {
        val heights = FloatArray(256 * 256) { TERRAIN_HEIGHT }
        val footprints = sceneObjects.map { obj ->
            Triple(obj.x, obj.y, maxOf(obj.sx, obj.sy) * 1.5f)
        }
        val pixels = MapTiles.renderTerrainTileArgb(
            heights = heights,
            waterHeight = WATER_HEIGHT,
            size = size,
            objectFootprints = footprints,
        )
        return MapTiles.encodePng(size, size, pixels)
    }

    override fun close() {
        val scheduler: ScheduledExecutorService?
        val httpSocket: ServerSocket?
        val udpSocket: DatagramSocket?
        val accept: Thread?
        val udpReader: Thread?
        val openSockets: List<Socket>
        synchronized(this) {
            if (!running) return
            running = false
            synchronized(physicsLock) {
                val _ = physicsTask?.cancel(false)
                physicsTask = null
                scheduler = physicsScheduler
                physicsScheduler = null
                scheduler?.shutdownNow()
            }
            httpSocket = http
            http = null
            udpSocket = udp
            udp = null
            accept = acceptThread
            acceptThread = null
            udpReader = udpThread
            udpThread = null
            openSockets = activeHttpSockets.toList()
            activeHttpSockets.clear()
            try {
                httpSocket?.close()
            } catch (_: java.io.IOException) { }
            udpSocket?.close()
            for (socket in openSockets) {
                try {
                    socket.close()
                } catch (_: java.io.IOException) { }
            }
            workers.shutdownNow()
            peerByAgent.clear()
            peerByCircuit.clear()
            capabilityOwners.clear()
            loginFailures.clear()
        }
        val current = Thread.currentThread()
        try {
            if (accept != null && accept !== current) {
                accept.join(2_000)
            }
            if (udpReader != null && udpReader !== current) {
                udpReader.join(2_000)
            }
            // Close any HTTP client socket accepted just as httpSocket was closing.
            for (socket in activeHttpSockets.toList()) {
                activeHttpSockets.remove(socket)
                try {
                    socket.close()
                } catch (_: java.io.IOException) { }
            }
            val _ = scheduler?.awaitTermination(2, TimeUnit.SECONDS)
            val _ = workers.awaitTermination(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private object FlatTerrainEncoder {
        private val quantize = FloatArray(256) { 1f / (1f + 2f * ((it % 16) + (it / 16))) }
        private val cosines = FloatArray(256).also { table ->
            val halfPiOver16 = PI.toFloat() * 0.5f / 16f
            for (u in 0 until 16) for (n in 0 until 16) table[u * 16 + n] = cos((2f * n + 1f) * u * halfPiOver16)
        }
        private const val INV_SQRT2 = 0.7071067811865475f

        fun layer(x: Int, y: Int, heights: FloatArray): ByteArray {
            require(heights.size == 256)
            val min = heights.min()
            val max = heights.max()
            val range = ((max - min) + 1f).toInt()
            val prequant = 10
            val premult = (1f / range) * (1 shl prequant)
            val offset = (1 shl (prequant - 1)).toFloat() + min * premult
            val block = FloatArray(256) { heights[it] * premult - offset }
            val temp = FloatArray(256)
            for (row in 0 until 16) {
                val start = row * 16
                var total = 0f
                for (n in 0 until 16) total += block[start + n]
                temp[start] = INV_SQRT2 * total
                for (u in 1 until 16) {
                    total = 0f
                    for (n in 0 until 16) total += block[start + n] * cosines[u * 16 + n]
                    temp[start + u] = total
                }
            }
            val coefficients = IntArray(256)
            val zigzag = TerrainDecoder.copyMatrix
            for (col in 0 until 16) {
                var total = 0f
                for (n in 0 until 16) total += temp[16 * n + col]
                coefficients[zigzag[col]] = (INV_SQRT2 * total * (2f / 16f) * quantize[col]).toInt()
                for (u in 1 until 16) {
                    total = 0f
                    for (n in 0 until 16) total += temp[16 * n + col] * cosines[u * 16 + n]
                    coefficients[zigzag[16 * u + col]] = (total * (2f / 16f) * quantize[16 * u + col]).toInt()
                }
            }
            var wordBits = 2
            for (v in coefficients) {
                var value = abs(v)
                var bits = 0
                while (value > 0) {
                    bits++
                    value = value shr 1
                }
                wordBits = maxOf(wordBits, bits + 1)
            }
            val writer = BitWriter()
            writer.bits(264, 16)
            writer.bits(16, 8)
            writer.bits(TerrainDecoder.LAYER_LAND, 8)
            writer.bits((136 and 0xF0) or (wordBits - 2), 8)
            writer.float(min)
            writer.bits(range, 16)
            writer.bits((y and 0x1F) + (x shl 5), 10)
            for (i in coefficients.indices) {
                val value = coefficients[i]
                when {
                    value == 0 && (i until coefficients.size).all { coefficients[it] == 0 } -> {
                        writer.bits(2, 2)
                        break
                    }

                    value == 0 -> writer.bits(0, 1)

                    else -> {
                        writer.bits(if (value < 0) 7 else 6, 3)
                        writer.bits(abs(value), wordBits)
                    }
                }
            }
            writer.bits(97, 8)
            return writer.toByteArray()
        }
    }

    companion object {
        const val DEFAULT_HTTP_PORT = 19000
        const val DEFAULT_UDP_PORT = 19001
        const val REGION_NAME = "Linkpoint Local"
        const val REGION_X = 1000
        const val REGION_Y = 1000
        internal const val LOCAL_REGION_HANDLE: Long = ((REGION_X.toLong() * 256L) shl 32) or ((REGION_Y.toLong() * 256L) and 0xFFFFFFFFL)
        const val TERRAIN_HEIGHT = 24f
        const val WATER_HEIGHT = 20f
        const val SPAWN_X = 128f
        const val SPAWN_Y = 128f
        const val SPAWN_Z = TERRAIN_HEIGHT + LocalSimPhysics.STANDING_HALF_HEIGHT
        const val MAX_HTTP_WORKERS = 16
        const val MAX_HTTP_QUEUE_CAPACITY = 32
        const val MAX_LOGIN_FAILURES = 5
        const val LOGIN_LOCKOUT_MS = 60_000L
        private const val MAX_TRACKED_AUTH_IPS = 256
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 1 * 1024 * 1024
        private const val EVENT_QUEUE_POLL_MS = 8_000L
        private val MAP_TILE_REGEX = Regex("""map-(\d+)-(\d+)-(\d+)-objects\.jpg""")
        private val REGION_ID = UUID.nameUUIDFromBytes("linkpoint-local-region".toByteArray(Charsets.UTF_8))
        val LIBRARY_OWNER_ID: UUID = UUID.fromString("11111111-1111-0000-0000-000100bba000")
        val LIBRARY_ROOT_ID: UUID = UUID.nameUUIDFromBytes("linkpoint-local-library-root".toByteArray(Charsets.UTF_8))
        private val DEFAULT_SCENE_PRIMS = listOf(
            LocalScenePrim(1, "Welcome Monolith", 128f, 122f, TERRAIN_HEIGHT + 1f, 2f, 2f, 2f),
            LocalScenePrim(2, "East Pillar", 134f, 128f, TERRAIN_HEIGHT + 1.5f, 2f, 2f, 3f),
            LocalScenePrim(3, "West Platform", 122f, 128f, TERRAIN_HEIGHT + 1f, 3f, 3f, 2f),
            LocalScenePrim(4, "North Marker", 128f, 134f, TERRAIN_HEIGHT + 1f, 3f, 3f, 2f),
        )
        internal val SCENE_COLLIDERS: List<LocalSimPhysics.PrimCollider> = DEFAULT_SCENE_PRIMS.map {
            LocalSimPhysics.PrimCollider(it.localId, it.x, it.y, it.z, it.sx, it.sy, it.sz)
        }

        internal fun animationsFor(state: LocalSimPhysics.AvatarPhysicsState): List<UUID> {
            if (state.seatedOnLocalId != 0L) return listOf(AvatarAnimations.PRIM_SIT_ID)
            if (state.sittingOnGround) return listOf(AvatarAnimations.SIT_GROUND_IDS.first())
            val horizSpeed = hypot(state.vx, state.vy)
            return when {
                state.flying -> when {
                    horizSpeed > 0.1f -> listOf(AvatarAnimations.FLY_ID)
                    state.vz > 0.1f -> listOf(AvatarAnimations.HOVER_UP_ID)
                    state.vz < -0.1f -> listOf(AvatarAnimations.HOVER_DOWN_ID)
                    else -> listOf(AvatarAnimations.HOVER_ID)
                }

                !state.grounded -> if (state.vz > 0f) {
                    listOf(AvatarAnimations.JUMP_ID)
                } else {
                    listOf(AvatarAnimations.FALL_ID)
                }

                state.crouching -> if (horizSpeed > 0.1f) {
                    listOf(AvatarAnimations.CROUCH_WALK_ID)
                } else {
                    listOf(AvatarAnimations.CROUCH_ID)
                }

                horizSpeed > 3.6f -> listOf(AvatarAnimations.RUN_ID)

                horizSpeed > 0.1f -> listOf(AvatarAnimations.WALK_ID)

                else -> listOf(AvatarAnimations.STAND_ID)
            }
        }

        private fun defaultSpawnState() = LocalSimPhysics.AvatarPhysicsState(
            x = SPAWN_X,
            y = SPAWN_Y,
            z = SPAWN_Z,
            supportHeight = TERRAIN_HEIGHT,
        )
    }
}
