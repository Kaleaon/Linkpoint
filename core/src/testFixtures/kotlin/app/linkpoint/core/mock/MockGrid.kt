package app.linkpoint.core.mock

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.*
import app.linkpoint.core.scene.*
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A small fake Second Life grid for tests and demos: an XML-RPC login service, a seed capability
 * with an event queue and texture/mesh services, and a UDP simulator that streams a populated
 * region (terrain, prims, a mesh, a sculpt, textures, particles, avatars, one moving object).
 *
 * Everything the simulator sends is built with the encoders in this package, so the viewer's real
 * decoders are exercised end to end.
 */
class MockGrid(
    private val httpPort: Int = 0,
    private val simPort: Int = 0,
    /** The address the client should use to reach this machine (10.0.2.2 from an Android emulator). */
    private val advertisedHost: String = "127.0.0.1",
    private val bindAddress: String = "0.0.0.0",
    /** Optional deterministic delay (ms) applied before processing/acknowledging inbound UDP packets. */
    @Volatile var udpDelayMs: Long = 0L,
    /** Optional deterministic delay (ms) applied before replying to HTTP capability endpoints. */
    @Volatile var httpCapabilityDelayMs: Long = 0L,
    /** Optional initial count of inbound UDP packets to drop deterministically (simulating burst loss). */
    initialUdpBurstDropCount: Int = 0,
    /** Optional filter restricting burst drops to specific UDP message IDs (empty = drop any inbound packet). */
    @Volatile var burstDropMessageIds: Set<Int> = emptySet(),
    /** Optional deterministic seeded mobile network fault profile (null = zero-impairment loopback default). */
    networkFaultProfile: MockNetworkFaultProfile? = null,
    regionCount: Int = MockMultiRegionCatalog.DEFAULT_REGION_COUNT,
) : AutoCloseable {
    val agent: UUID = UUID.fromString("11111111-2222-3333-4444-555555555555")
    val session: UUID = UUID.fromString("66666666-7777-8888-9999-000000000000")
    val circuitCode = 424242
    val regionCatalog: MockMultiRegionCatalog = MockMultiRegionCatalog(regionCount)
    val regions: List<MockRegionSpec> get() = regionCatalog.regions

    @Volatile var activeRegionIndex: Int = 0
        private set

    val activeRegion: MockRegionSpec get() = regionCatalog.regionAt(activeRegionIndex)
    val regionName: String get() = activeRegion.name
    val teleportHistory = java.util.concurrent.CopyOnWriteArrayList<String>()
    val teleportsCompleted = java.util.concurrent.atomic.AtomicInteger()

    private lateinit var http: HttpServer
    private lateinit var udp: DatagramSocket
    val loginUrl: String get() = "http://$advertisedHost:${http.address.port}/login"
    val udpPort: Int get() = udp.localPort

    @Volatile private var running = true

    // Written by the UDP loop thread and read by scenario/test threads that send packets;
    // without @Volatile a scenario thread can keep routing to a stale (previous-circuit)
    // socket after the viewer has opened its destination circuit.
    @Volatile private var client: java.net.SocketAddress? = null

    @Volatile private var retiredClient: java.net.SocketAddress? = null

    // Incremented from the UDP loop, scenario, and test threads alike. A plain Int race
    // can hand two reliable packets the same sequence number, and the viewer's circuit
    // then drops the second one as a duplicate (e.g. a TeleportFinish that never arrives).
    private val seq = java.util.concurrent.atomic.AtomicInteger(0)
    val chatReceived = java.util.concurrent.CopyOnWriteArrayList<String>()
    val chatMessagesWithChannel = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, String>>()
    val inventoryFolderRequests = java.util.concurrent.CopyOnWriteArrayList<UUID>()

    /** Item IDs requested via `FetchInventory2` (`/fetch-item`), in arrival order. */
    val inventoryItemRequests = java.util.concurrent.CopyOnWriteArrayList<UUID>()

    /** Each `FetchInventoryDescendents2` POST request's list of requested folder IDs, in arrival order. */
    val inventoryFetchBatchRequests = java.util.concurrent.CopyOnWriteArrayList<List<UUID>>()
    val extraSkeletonFolders = java.util.concurrent.CopyOnWriteArrayList<MockInventoryFolderSpec>()
    val extraFolderItems = java.util.concurrent.ConcurrentHashMap<UUID, List<MockInventoryItemSpec>>()

    @Volatile var failInventoryFetch: Boolean = false

    /** When true, do not automatically reply to `Msg.AgentWearablesRequest` with `Msg.AgentWearablesUpdate`. */
    @Volatile var suppressAgentWearablesUpdate: Boolean = false

    /** Maximum number of requested folders returned per `/inv` POST (set to 1 to simulate a single-folder server). */
    @Volatile var maxInventoryFoldersPerResponse: Int = Int.MAX_VALUE

    /** Whether to reply to `Msg.LinkInventoryItem` with `Msg.UpdateCreateInventoryItem`. */
    @Volatile var replyToLinkInventoryItem: Boolean = true
    val packetsReceived = java.util.concurrent.CopyOnWriteArrayList<Int>()
    private val _activityVersion = MutableStateFlow(0L)

    /** Monotonic counter incremented after each inbound UDP packet or HTTP request is processed. */
    val activityVersion: StateFlow<Long> = _activityVersion.asStateFlow()
    val lureAccepted = java.util.concurrent.CopyOnWriteArrayList<UUID>()
    val friendshipAccepted = java.util.concurrent.CopyOnWriteArrayList<UUID>()
    val friendshipDeclined = java.util.concurrent.CopyOnWriteArrayList<UUID>()
    val textureRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
    val meshRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
    val soundRequests = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** ExtEnvironment request query strings (`?parcelid=...`, or null for the region default), in arrival order. */
    val envQueries = java.util.concurrent.CopyOnWriteArrayList<String?>()
    val touchesReceived = java.util.concurrent.CopyOnWriteArrayList<RecordedTouch>()
    val sitRequestsReceived = java.util.concurrent.CopyOnWriteArrayList<Pair<UUID, Vec3>>()
    val agentSitCount = java.util.concurrent.atomic.AtomicInteger()
    val sitOnGroundCount = java.util.concurrent.atomic.AtomicInteger()
    val standUpCount = java.util.concurrent.atomic.AtomicInteger()
    val standUpPacketsSeen = java.util.concurrent.atomic.AtomicInteger()
    val controlFlagsReceived = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val selectedObjectsReceived = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val deselectedObjectsReceived = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val detachedObjectsReceived = java.util.concurrent.CopyOnWriteArrayList<Long>()

    @Volatile var pendingSitTargetId: UUID? = null

    @Volatile var seatedOnLocalId: Long = 0L

    @Volatile var groundSeated: Boolean = false

    /**
     * Set by `TeleportLocationRequest`, cleared on the destination
     * `CompleteAgentMovement`: teleport arrival is standing, so the destination
     * presence must not inherit the origin's seated state. All mock regions share
     * this one state, unlike real simulators where origin and destination are
     * separate presences.
     */
    @Volatile private var teleportArrivalPending: Boolean = false

    @Volatile var holdGroundSitOnStandUp: Boolean = false

    /** When true, ignore incoming `SIT_ON_GROUND` flags (simulating unconfirmed ground-sit). */
    @Volatile var ignoreSitOnGround: Boolean = false

    /** When true, do not immediately send a parented `ObjectUpdate` upon receiving `AgentSit`. */
    @Volatile var deferAgentSitParenting: Boolean = false

    /** Optional hook to customize the `AvatarSitResponse` sent for `AgentRequestSit` (return null to suppress response). */
    @Volatile var sitResponseProvider: ((UUID, Vec3) -> Incoming.AvatarSitResponse?)? = null

    /** Number of initial `STAND_UP` AgentUpdate packets to ignore (simulating UDP packet loss). */
    @Volatile var dropInitialStandUpPackets: Int = 0
    private val droppedStandUpPackets = java.util.concurrent.atomic.AtomicInteger()

    /** Optional single UDP message ID filter for burst drop injection (`null` = not restricted). */
    @Volatile var udpBurstDropMessageId: Int? = null

    private val remainingUdpBurstDrops = java.util.concurrent.atomic.AtomicInteger(initialUdpBurstDropCount.coerceAtLeast(0))

    /** Total inbound UDP packets dropped by the burst-loss injector or active fault profile. */
    val droppedUdpPacketsCount = java.util.concurrent.atomic.AtomicInteger()

    /** Total outbound (server-to-client) UDP packets dropped by the active fault profile. */
    val droppedDownlinkUdpPacketsCount = java.util.concurrent.atomic.AtomicInteger()

    /** Total HTTP capability response bytes delayed by the active fault profile's bandwidth throttler. */
    val throttledHttpBytesTotal = java.util.concurrent.atomic.AtomicLong()

    /** Last UDP delay (ms) injected by the active fault profile or fixed [udpDelayMs]. */
    val lastInjectedUdpDelayMs = java.util.concurrent.atomic.AtomicLong()

    /** Last HTTP capability delay (ms) injected by the active fault profile or fixed [httpCapabilityDelayMs]. */
    val lastInjectedHttpDelayMs = java.util.concurrent.atomic.AtomicLong()

    @Volatile private var faultEngine: DeterministicFaultEngine? = networkFaultProfile?.let { DeterministicFaultEngine(it) }

    /** Active deterministic seeded mobile network fault profile (`null` = zero-impairment default). */
    var networkFaultProfile: MockNetworkFaultProfile?
        get() = faultEngine?.profile
        set(value) {
            faultEngine = value?.let { DeterministicFaultEngine(it) }
        }

    /** Alias for [droppedUdpPacketsCount] for callers tracking dropped packets via [dropNextUdpPackets]. */
    val udpDroppedPackets: java.util.concurrent.atomic.AtomicInteger
        get() = droppedUdpPacketsCount

    /** Remaining inbound UDP packets scheduled to be dropped by the burst-loss injector. */
    var udpBurstDropCount: Int
        get() = remainingUdpBurstDrops.get()
        set(value) {
            remainingUdpBurstDrops.set(value.coerceAtLeast(0))
        }

    /** Schedules a deterministic burst of [count] inbound UDP packet drops (optionally filtered to [messageIds]). */
    fun injectUdpBurstDrop(count: Int, messageIds: Set<Int> = emptySet()) {
        udpBurstDropMessageId = null
        burstDropMessageIds = messageIds
        remainingUdpBurstDrops.set(count.coerceAtLeast(0))
    }

    /** Schedule the next [count] inbound UDP packets (optionally filtered to [messageId]) to be dropped. */
    fun dropNextUdpPackets(count: Int, messageId: Int? = null) {
        udpBurstDropMessageId = messageId
        burstDropMessageIds = emptySet()
        remainingUdpBurstDrops.set(count.coerceAtLeast(0))
    }

    private val udpDelayLock = Any()

    @Volatile private var udpDelayExecutor: java.util.concurrent.ScheduledExecutorService? = null

    private fun shouldDropInboundPacket(messageId: Int): Boolean {
        val singleFilter = udpBurstDropMessageId
        if (singleFilter != null && messageId != singleFilter) return false
        val setFilter = burstDropMessageIds
        if (setFilter.isNotEmpty() && messageId !in setFilter) return false
        while (true) {
            val remaining = remainingUdpBurstDrops.get()
            if (remaining <= 0) return false
            if (remainingUdpBurstDrops.compareAndSet(remaining, remaining - 1)) {
                val _ = droppedUdpPacketsCount.incrementAndGet()
                return true
            }
        }
    }

    private fun getOrCreateUdpDelayExecutor(): java.util.concurrent.ScheduledExecutorService {
        udpDelayExecutor?.let { return it }
        return synchronized(udpDelayLock) {
            udpDelayExecutor ?: java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "mockgrid-udp-delay").apply { isDaemon = true }
            }.also { udpDelayExecutor = it }
        }
    }

    data class MockInventoryFolderSpec(
        val id: UUID,
        val parentId: UUID,
        val name: String,
        val typeDefault: Int = -1,
    )

    data class MockInventoryItemSpec(
        val id: UUID,
        val parentId: UUID,
        val name: String,
        val assetType: Int,
        val invType: Int = assetType,
        val assetId: UUID = UUID(200, id.leastSignificantBits),
        val flags: Int = 0,
        val desc: String = "$name (mock)",
    )

    data class RecordedTouch(
        val isDeGrab: Boolean,
        val localId: Long,
        val faceIndex: Int,
        val position: Vec3,
        val uv: Vec3,
        val st: Vec3,
        val normal: Vec3 = Vec3.ZERO,
        val binormal: Vec3 = Vec3.ZERO,
        val isUpdate: Boolean = false,
        val objectId: UUID? = null,
        val timeSinceLastMs: Long = 0L,
    )

    @Volatile var currentBalance: Int = 1234
    data class RecordedTransfer(val sourceId: UUID, val destId: UUID, val amount: Int, val transactionType: Int, val description: String)
    val moneyTransfers = java.util.concurrent.CopyOnWriteArrayList<RecordedTransfer>()
    val payPriceConfigs = java.util.concurrent.ConcurrentHashMap<UUID, Pair<Int, List<Int>>>()
    val objectMetadata = java.util.concurrent.ConcurrentHashMap<UUID, Triple<UUID, String, String>>()

    companion object {
        val TEX_CHECKER = UUID.fromString("c0c0c0c0-0000-4000-8000-000000000001")
        val TEX_PLASMA = UUID.fromString("c0c0c0c0-0000-4000-8000-000000000002")
        val TEX_SCULPT = UUID.fromString("c0c0c0c0-0000-4000-8000-000000000003")
        val TERRAIN_DETAIL = listOf(4, 5, 6, 7).map { UUID.fromString("c0c0c0c0-0000-4000-8000-00000000000$it") }
        val MESH_PYRAMID = UUID.fromString("d0d0d0d0-0000-4000-8000-000000000001")

        /** A half-second 440 Hz tone (Ogg Vorbis): the sound the mock region's speaker loops and its trigger plays once. */
        val SOUND_TONE = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000001")
        const val WATER = 20f
        val INV_ROOT: UUID = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000000")
        val INV_TEXTURES: UUID = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000001")
        val INV_OBJECTS: UUID = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000002")
        val INV_NOTES: UUID = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000003")
        val INV_CARDS: UUID = UUID.fromString("e0e0e0e0-0000-4000-8000-000000000004")
        val LURE_ID: UUID = UUID.fromString("f0f0f0f0-0000-4000-8000-000000000001")
        val FRIEND_OFFER_ID: UUID = UUID.fromString("f0f0f0f0-0000-4000-8000-000000000002")
        val GROUP_ID: UUID = UUID.fromString("a0a0a0a0-0000-4000-8000-000000000001")

        /** The mock region's ground height at a region position. */
        fun height(x: Float, y: Float): Float = 26f + 6f * sin(x / 37f) * cos(y / 29f) + 4f * sin((x + y) / 53f)

        fun resource(name: String): ByteArray = MockGrid::class.java.getResourceAsStream("/mock/$name")?.use { it.readBytes() } ?: error("missing fixture $name")

        private val TEXTURE_FILES = mapOf(
            TEX_CHECKER to "checker.j2k",
            TEX_PLASMA to "tex_plasma.j2k",
            TEX_SCULPT to "sculpt_sphere.j2k",
            TERRAIN_DETAIL[0] to "dirt.j2k",
            TERRAIN_DETAIL[1] to "grass.j2k",
            TERRAIN_DETAIL[2] to "mount.j2k",
            TERRAIN_DETAIL[3] to "rock.j2k",
        )
    }

    fun start(): MockGrid {
        http = HttpServer.create(InetSocketAddress(java.net.InetAddress.getByName(bindAddress), httpPort), 0)
        http.executor = java.util.concurrent.Executors.newCachedThreadPool()
        http.createContext("/login") { ex -> reply(ex, 200, "text/xml", loginResponse().toByteArray()) }
        http.createContext("/seed") { ex ->
            val regionParam = ex.requestURI.query?.substringAfter("region=", "")?.substringBefore('&')?.toIntOrNull()
            val eqSuffix = if (regionParam != null) "?region=$regionParam" else ""
            val base = "http://$advertisedHost:${http.address.port}"
            val caps = mapOf(
                "EventQueueGet" to "$base/eq$eqSuffix",
                "GetTexture" to "$base/tex",
                "GetMesh2" to "$base/mesh",
                "FetchInventoryDescendents2" to "$base/inv",
                "FetchInventory2" to "$base/fetch-item",
                "ExtEnvironment" to "$base/env",
                "ViewerAsset" to "$base/asset",
            )
            reply(ex, 200, "application/llsd+xml", Llsd.toXml(caps).toByteArray())
        }
        val eqPollsByRegion = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()
        http.createContext("/eq") { ex ->
            val _ = ex.requestBody.readBytes()
            val eqRegion = ex.requestURI.query?.substringAfter("region=", "")?.substringBefore('&')?.toIntOrNull() ?: activeRegionIndex
            val eqPolls = eqPollsByRegion.computeIfAbsent(eqRegion) { java.util.concurrent.atomic.AtomicInteger() }
            val currentRegion = regionCatalog.regionAt(eqRegion)
            if (eqPolls.getAndIncrement() == 0) {
                // The first poll carries the events a region sends on arrival: groups and the parcel.
                val events = listOf(
                    mapOf(
                        "message" to "AgentGroupDataUpdate",
                        "body" to mapOf(
                            "GroupData" to listOf(
                                mapOf("GroupID" to GROUP_ID, "GroupName" to "Mock Builders", "AcceptNotices" to true),
                                mapOf("GroupID" to UUID(7, 7), "GroupName" to "Alpha Club", "AcceptNotices" to false),
                            ),
                        ),
                    ),
                    mapOf(
                        "message" to "ParcelProperties",
                        "body" to mapOf(
                            "ParcelData" to listOf(
                                mapOf(
                                    "LocalID" to 3, "Name" to if (currentRegion.index == 0) "Mock Parcel" else "${currentRegion.name} Parcel", "Desc" to "A parcel for testing", "Area" to 4096, "OwnerID" to agent,
                                    "MaxPrims" to 468, "TotalPrims" to 15, "MusicURL" to "http://music.example/stream",
                                    "MediaURL" to "http://media.example/demo.mp4", "MediaID" to currentRegion.checkerTextureId, "MediaAutoScale" to true,
                                ),
                            ),
                            "MediaData" to listOf(mapOf("MediaDesc" to "Mock demo reel", "MediaType" to "video/mp4", "MediaWidth" to 320, "MediaHeight" to 240, "MediaLoop" to true)),
                        ),
                    ),
                )
                reply(ex, 200, "application/llsd+xml", Llsd.toXml(mapOf("id" to 1, "events" to events)).toByteArray())
            } else {
                // Long poll: nothing to report; answer after a pause like a real event queue timing out.
                try {
                    Thread.sleep(8000)
                } catch (_: InterruptedException) { }
                reply(ex, 200, "application/llsd+xml", Llsd.toXml(mapOf("id" to eqPolls.get(), "events" to emptyList<Any>())).toByteArray())
            }
        }
        http.createContext("/env") { ex ->
            envQueries += ex.requestURI.query
            // A day cycle with a single sunny sky frame and a water frame.
            val body = mapOf(
                "environment" to mapOf(
                    "day_length" to 14400,
                    "day_offset" to 0,
                    "day_cycle" to mapOf(
                        "tracks" to listOf(listOf(mapOf("key_keyframe" to 0.0, "key_name" to "w")), listOf(mapOf("key_keyframe" to 0.0, "key_name" to "s"))),
                        "frames" to mapOf(
                            "w" to mapOf("type" to "water", "water_fog_color" to listOf(0.05, 0.2, 0.3), "water_fog_density" to 2.0),
                            "s" to mapOf(
                                "type" to "sky",
                                "sunlight_color" to listOf(0.73, 0.78, 0.9),
                                "sun_rotation" to listOf(0.0, -0.5, 0.0, 0.8660254),
                                "legacy_haze" to mapOf("ambient_color" to listOf(0.25, 0.25, 0.25), "blue_horizon" to listOf(0.5, 0.5, 0.64), "blue_density" to listOf(0.24, 0.45, 0.76), "haze_density" to 0.7, "haze_horizon" to 0.19, "density_multiplier" to 0.0001),
                            ),
                        ),
                    ),
                ),
            )
            reply(ex, 200, "application/llsd+xml", Llsd.toXml(body).toByteArray())
        }
        http.createContext("/inv") { ex ->
            val req = Llsd.parseXml(ex.requestBody.readBytes()) as? Map<*, *>
            val requestedFolders = (req?.get("folders") as? List<*>)
                .orEmpty()
                .mapNotNull { (it as? Map<*, *>)?.get("folder_id") as? UUID }
            inventoryFetchBatchRequests += requestedFolders
            inventoryFolderRequests += requestedFolders
            if (failInventoryFetch) {
                reply(ex, 503, "text/plain", ByteArray(0))
                return@createContext
            }
            val limit = maxInventoryFoldersPerResponse.coerceAtLeast(0)
            val responseFolders = requestedFolders.take(limit).map { asked ->
                val defaultChildren = when (asked) {
                    INV_ROOT -> listOf(
                        Triple(INV_TEXTURES, "Textures", 0),
                        Triple(INV_OBJECTS, "Objects", 6),
                        Triple(INV_NOTES, "Notecards", 7),
                        Triple(INV_CARDS, "Calling Cards", 2),
                    )

                    else -> emptyList()
                }
                val extraChildren = extraSkeletonFolders
                    .filter { it.parentId == asked }
                    .map { Triple(it.id, it.name, it.typeDefault) }
                val children = defaultChildren + extraChildren
                val defaultItems = when (asked) {
                    INV_TEXTURES -> listOf(
                        MockInventoryItemSpec(UUID(100, 1), INV_TEXTURES, "Checker board", 0),
                        MockInventoryItemSpec(UUID(100, 2), INV_TEXTURES, "Grass", 0),
                    )

                    INV_NOTES -> listOf(MockInventoryItemSpec(UUID(100, 3), INV_NOTES, "Read me", 7))

                    INV_OBJECTS -> listOf(MockInventoryItemSpec(UUID(100, 4), INV_OBJECTS, "Red box", 6))

                    else -> emptyList()
                }
                val items = defaultItems + extraFolderItems[asked].orEmpty()
                mapOf(
                    "folder_id" to asked,
                    "owner_id" to agent,
                    "version" to 1,
                    "descendents" to children.size + items.size,
                    "categories" to children.map { (id, name, typeDefault) ->
                        mapOf("category_id" to id, "parent_id" to asked, "name" to name, "type_default" to typeDefault, "version" to 1)
                    },
                    "items" to items.map { item ->
                        mapOf(
                            "item_id" to item.id,
                            "parent_id" to item.parentId,
                            "name" to item.name,
                            "type" to item.assetType,
                            "inv_type" to item.invType,
                            "desc" to item.desc,
                            "asset_id" to item.assetId,
                            "flags" to item.flags,
                        )
                    },
                )
            }
            val body = mapOf("folders" to responseFolders)
            reply(ex, 200, "application/llsd+xml", Llsd.toXml(body).toByteArray())
        }
        http.createContext("/fetch-item") { ex ->
            val req = Llsd.parseXml(ex.requestBody.readBytes()) as? Map<*, *>
            val requestedItems = (req?.get("items") as? List<*>)
                .orEmpty()
                .mapNotNull { (it as? Map<*, *>)?.get("item_id") as? UUID }
            inventoryItemRequests += requestedItems
            if (failInventoryFetch) {
                reply(ex, 503, "text/plain", ByteArray(0))
                return@createContext
            }
            val allById = LinkedHashMap<UUID, MockInventoryItemSpec>()
            for (items in extraFolderItems.values) {
                for (item in items) {
                    allById[item.id] = item
                }
            }
            val found = requestedItems.mapNotNull { id ->
                allById[id]?.let { item ->
                    mapOf(
                        "item_id" to item.id,
                        "parent_id" to item.parentId,
                        "name" to item.name,
                        "type" to item.assetType,
                        "inv_type" to item.invType,
                        "desc" to item.desc,
                        "asset_id" to item.assetId,
                        "flags" to item.flags,
                    )
                }
            }
            val body = mapOf("items" to found)
            reply(ex, 200, "application/llsd+xml", Llsd.toXml(body).toByteArray())
        }
        http.createContext("/tex") { ex ->
            val id = ex.requestURI.query?.substringAfter("texture_id=")?.substringBefore('&').orEmpty()
            textureRequests += id
            val uuid = runCatching { UUID.fromString(id) }.getOrNull()
            val file = uuid?.let { regionCatalog.textureFixtureFor(it) ?: TEXTURE_FILES[it] }
            if (file == null) reply(ex, 404, "text/plain", ByteArray(0)) else reply(ex, 200, "image/x-j2c", resource(file))
        }
        http.createContext("/asset") { ex ->
            val query = ex.requestURI.query.orEmpty()
            val soundId = query.substringAfter("sound_id=", "").substringBefore('&')
            val notecardId = query.substringAfter("notecard_id=", "").substringBefore('&')
            if (soundId.isNotEmpty()) soundRequests += soundId
            when {
                soundId == SOUND_TONE.toString() -> reply(ex, 200, "application/ogg", resource("tone.ogg"))

                notecardId == UUID(200, 3).toString() -> {
                    val payload = app.linkpoint.core.inventory.NotecardParser.encodeLindenNotecard(
                        "Welcome to Mock Isle!\n\nThis is a UTF-8 notecard served over ViewerAsset.",
                    )
                    reply(ex, 200, "application/vnd.ll.notecard", payload)
                }

                else -> reply(ex, 404, "text/plain", ByteArray(0))
            }
        }
        http.createContext("/mesh") { ex ->
            val id = ex.requestURI.query?.substringAfter("mesh_id=")?.substringBefore('&').orEmpty()
            meshRequests += id
            val uuid = runCatching { UUID.fromString(id) }.getOrNull()
            val isKnownMesh = id == MESH_PYRAMID.toString() || (uuid != null && regionCatalog.isMeshAsset(uuid))
            if (isKnownMesh) reply(ex, 200, "application/vnd.ll.mesh", Wire.pyramidMesh()) else reply(ex, 404, "text/plain", ByteArray(0))
        }
        http.start()

        udp = DatagramSocket(simPort, java.net.InetAddress.getByName(bindAddress)).apply { soTimeout = 200 }
        Thread(::udpLoop, "mockgrid-udp").apply {
            isDaemon = true
            start()
        }
        return this
    }

    private fun reply(ex: HttpExchange, status: Int, type: String, body: ByteArray) {
        val faultDelayMs = if (ex.requestURI.path != "/login") {
            faultEngine?.let { engine ->
                val decision = engine.nextHttpDecision(body.size)
                if (body.isNotEmpty() && engine.profile.bandwidthBytesPerSec > 0L) {
                    val _ = throttledHttpBytesTotal.addAndGet(body.size.toLong())
                }
                decision.delayMs
            } ?: 0L
        } else {
            0L
        }
        val totalCapDelayMs = (httpCapabilityDelayMs + faultDelayMs).coerceAtLeast(0L)
        if (totalCapDelayMs > 0L && ex.requestURI.path != "/login") {
            lastInjectedHttpDelayMs.set(totalCapDelayMs)
            sleep(totalCapDelayMs)
        }
        _activityVersion.update { it + 1L }
        try {
            ex.responseHeaders.add("Content-Type", type)
            ex.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
            ex.close()
        } catch (_: java.io.IOException) { /* client went away */ }
    }

    private fun loginResponse(): String = """<?xml version="1.0"?><methodResponse><params><param><value><struct>
        <member><name>login</name><value><string>true</string></value></member>
        <member><name>agent_id</name><value><string>$agent</string></value></member>
        <member><name>session_id</name><value><string>$session</string></value></member>
        <member><name>secure_session_id</name><value><string>${UUID.randomUUID()}</string></value></member>
        <member><name>circuit_code</name><value><i4>$circuitCode</i4></value></member>
        <member><name>sim_ip</name><value><string>$advertisedHost</string></value></member>
        <member><name>sim_port</name><value><i4>${udp.localPort}</i4></value></member>
        <member><name>seed_capability</name><value><string>http://$advertisedHost:${http.address.port}/seed</string></value></member>
        <member><name>first_name</name><value><string>"Mock"</string></value></member>
        <member><name>last_name</name><value><string>Resident</string></value></member>
        <member><name>region_x</name><value><i4>256000</i4></value></member>
        <member><name>region_y</name><value><i4>256256</i4></value></member>
        <member><name>message</name><value><string>Welcome to the mock grid</string></value></member>
        <member><name>inventory-root</name><value><array><data><value><struct>
          <member><name>folder_id</name><value><string>$INV_ROOT</string></value></member></struct></value></data></array></value></member>
        <member><name>inventory-skeleton</name><value><array><data>
          ${folderXml(INV_ROOT, UUID(0, 0), "My Inventory", 8)}
          ${folderXml(INV_TEXTURES, INV_ROOT, "Textures", 0)}
          ${folderXml(INV_OBJECTS, INV_ROOT, "Objects", 6)}
          ${folderXml(INV_NOTES, INV_ROOT, "Notecards", 7)}
          ${folderXml(INV_CARDS, INV_ROOT, "Calling Cards", 2)}
          ${extraSkeletonFolders.joinToString("\n          ") { folderXml(it.id, it.parentId, it.name, it.typeDefault) }}
        </data></array></value></member>
        <member><name>buddy-list</name><value><array><data><value><struct>
          <member><name>buddy_id</name><value><string>$FRIEND</string></value></member>
          <member><name>buddy_rights_given</name><value><i4>1</i4></value></member>
          <member><name>buddy_rights_has</name><value><i4>1</i4></value></member>
        </struct></value></data></array></value></member>
        </struct></value></param></params></methodResponse>"""

    private fun folderXml(id: UUID, parent: UUID, name: String, type: Int) = "<value><struct>" +
        "<member><name>folder_id</name><value><string>$id</string></value></member>" +
        "<member><name>parent_id</name><value><string>$parent</string></value></member>" +
        "<member><name>name</name><value><string>$name</string></value></member>" +
        "<member><name>type_default</name><value><i4>$type</i4></value></member>" +
        "<member><name>version</name><value><i4>1</i4></value></member></struct></value>"

    private val FRIEND = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val OTHER_AVATAR = UUID.fromString("99999999-8888-7777-6666-555555555555")

    // ---- UDP simulator ------------------------------------------------------------------------------

    /** Send an owner-say (`chatType = 8`, `sourceType = 2` object) `ChatFromSimulator` packet to the connected viewer. */
    fun sendOwnerSay(sourceId: UUID, sourceName: String, message: String) {
        send(
            Msg.ChatFromSimulator,
            WireWriter()
                .str1(sourceName)
                .uuid(sourceId)
                .uuid(agent)
                .u8(2) // object
                .u8(8) // owner say
                .u8(1) // audible
                .vec3(128f, 128f, 25f)
                .str2(message)
                .toByteArray(),
        )
    }

    /** Send an `AgentWearablesUpdate` packet with the given [wearables] to the connected viewer. */
    fun sendAgentWearablesUpdate(
        wearables: List<app.linkpoint.core.model.WornWearable>,
        serial: Long = 1L,
    ) {
        val w = WireWriter().uuid(agent).uuid(session).u32(serial).u8(wearables.size)
        for (wearable in wearables) {
            w.uuid(wearable.itemId).uuid(wearable.assetId).u8(wearable.wearableType.code)
        }
        send(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true))
    }

    /** Optional test hook invoked on every decoded UDP packet received by this mock grid. */
    @Volatile
    var onUdpPacket: ((Packet) -> Unit)? = null

    /** Send a raw UDP message from the mock simulator to the connected viewer. */
    fun sendPacket(id: Int, body: ByteArray, reliable: Boolean = false) = send(Outgoing(id, body, reliable))

    private fun send(m: Outgoing, dest: java.net.SocketAddress? = client, extraDelayMs: Long = 0L) {
        val c = dest ?: return
        val b = PacketCodec.encode(seq.incrementAndGet(), if (m.reliable) PacketFlags.RELIABLE else 0, m.id, m.body)
        val downlinkDecision = faultEngine?.nextDownlinkDecision(b.size, messageId = m.id)
        if (downlinkDecision != null && downlinkDecision.drop) {
            val _ = droppedDownlinkUdpPacketsCount.incrementAndGet()
            _activityVersion.update { it + 1L }
            return
        }
        val delayMs = (udpDelayMs + (downlinkDecision?.delayMs ?: 0L) + extraDelayMs).coerceAtLeast(0L)
        if (delayMs > 0L) {
            lastInjectedUdpDelayMs.set(delayMs)
            try {
                val _ = getOrCreateUdpDelayExecutor().schedule(
                    {
                        if (!running) return@schedule
                        try {
                            udp.send(DatagramPacket(b, b.size, c))
                        } catch (_: java.io.IOException) { }
                    },
                    delayMs,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                )
            } catch (_: java.util.concurrent.RejectedExecutionException) { }
            return
        }
        try {
            udp.send(DatagramPacket(b, b.size, c))
        } catch (_: java.io.IOException) { }
    }

    private fun send(id: Int, body: ByteArray, dest: java.net.SocketAddress? = client, extraDelayMs: Long = 0L) = send(Outgoing(id, body, false), dest, extraDelayMs = extraDelayMs)

    private fun udpLoop() {
        val buf = ByteArray(2048)
        var orbit = 0f
        var lastOrbit = 0L
        var scenario: Thread? = null
        while (running) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                udp.receive(dp)
                val sender = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                when {
                    p.messageId == Msg.UseCircuitCode || p.messageId == Msg.CompleteAgentMovement -> {
                        val previousClient = client
                        if (previousClient != null && previousClient != sender) {
                            retiredClient = previousClient
                        }
                        client = sender
                    }

                    client == null || (p.messageId != Msg.PacketAck && sender != retiredClient) -> {
                        client = sender
                    }
                }
                if (shouldDropInboundPacket(p.messageId)) {
                    _activityVersion.update { it + 1L }
                    continue
                }
                val uplinkDecision = faultEngine?.nextUplinkDecision(dp.length)
                if (uplinkDecision != null && uplinkDecision.drop) {
                    val _ = droppedUdpPacketsCount.incrementAndGet()
                    _activityVersion.update { it + 1L }
                    continue
                }
                val uplinkDelayMs = uplinkDecision?.delayMs ?: 0L
                packetsReceived += p.messageId
                onUdpPacket?.invoke(p)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)), sender, extraDelayMs = uplinkDelayMs)
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        if (teleportArrivalPending) {
                            teleportArrivalPending = false
                            groundSeated = false
                            seatedOnLocalId = 0L
                            pendingSitTargetId = null
                        }
                        val regionForScenario = activeRegion
                        // Pin the whole arrival scenario to the circuit that completed
                        // movement. All mock regions share this one UDP socket, so the
                        // last-sender `client` can flip back to the origin circuit when
                        // its delayed PacketAck flush lands mid-scenario; routing by
                        // last sender then delivers AgentMovementComplete to the new
                        // circuit but RegionHandshake/terrain/objects to the old one,
                        // stranding the viewer with the new handle and the old name.
                        val gen = scenarioGeneration.incrementAndGet()
                        scenarioDone = false
                        scenario?.interrupt()
                        scenario = Thread(
                            { runScenario(regionForScenario, gen, sender) },
                            "mockgrid-scenario-${regionForScenario.index}",
                        ).apply {
                            isDaemon = true
                            start()
                        }
                    }

                    Msg.MapNameRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        r.u32()
                        r.u32()
                        r.bool() // Flags, EstateID, Godlike
                        val query = r.str1()
                        val matches = regionCatalog.findByName(query).take(255)
                        val w = WireWriter().uuid(agent).u32(0L).u8(matches.size)
                        for (region in matches) {
                            w.u16(region.gridX)
                                .u16(region.gridY)
                                .str1(region.name)
                                .u8(13) // Access
                                .u32(0L) // RegionFlags
                                .u8(WATER.toInt()) // WaterHeight
                                .u8(1) // Agents
                                .uuid(UUID(0, 0)) // MapImageID
                        }
                        send(Outgoing(Msg.MapBlockReply, w.toByteArray(), true), sender)
                    }

                    Msg.TeleportLocationRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val targetHandle = r.u64()
                        val target = regionCatalog.findByHandle(targetHandle) ?: activeRegion
                        activeRegionIndex = target.index
                        teleportHistory += target.name
                        teleportsCompleted.incrementAndGet()
                        teleportArrivalPending = true
                        val _ = scenarioGeneration.incrementAndGet()
                        scenarioDone = false
                        scenario?.interrupt()
                        send(Outgoing(Msg.TeleportStart, WireWriter().u32(0L).toByteArray(), true), sender)
                        send(
                            Outgoing(
                                Msg.TeleportProgress,
                                WireWriter().uuid(agent).u32(0L).str1("Teleporting to ${target.name}").toByteArray(),
                                true,
                            ),
                            sender,
                        )
                        val ipBytes = java.net.InetAddress.getByName(advertisedHost).address
                        val seedUrl = "http://$advertisedHost:${http.address.port}/seed?region=${target.index}"
                        send(
                            Outgoing(
                                Msg.TeleportFinish,
                                WireWriter()
                                    .uuid(agent)
                                    .u32(0L)
                                    .u8(ipBytes[0].toInt() and 0xFF)
                                    .u8(ipBytes[1].toInt() and 0xFF)
                                    .u8(ipBytes[2].toInt() and 0xFF)
                                    .u8(ipBytes[3].toInt() and 0xFF)
                                    .u8((udp.localPort ushr 8) and 0xFF)
                                    .u8(udp.localPort and 0xFF)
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

                    Msg.AgentWearablesRequest -> if (!suppressAgentWearablesUpdate) {
                        send(Msg.AgentWearablesUpdate, WireWriter().uuid(agent).uuid(session).u32(1).u8(0).toByteArray())
                    }

                    Msg.ChatFromViewer -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val text = r.str2()
                        r.u8()
                        val channel = r.s32()
                        chatReceived += text
                        chatMessagesWithChannel += channel to text
                        if (text == "give offers") {
                            fun im(dialog: Int, id: UUID, text: String) = send(
                                Msg.ImprovedInstantMessage,
                                WireWriter().uuid(OTHER_AVATAR).uuid(UUID(0, 0))
                                    .bool(false).uuid(agent).u32(0).uuid(UUID(0, 0)).vec3(0f, 0f, 0f).u8(0).u8(dialog).uuid(id).u32(0).str1("Visiting Avatar").str2(text).bin2(ByteArray(0)).u32(0).toByteArray(),
                            )
                            im(22, LURE_ID, "Join me at the beach")
                            im(38, FRIEND_OFFER_ID, "Be my friend?")
                        }
                        send(Msg.ChatFromSimulator, WireWriter().str1("Mock Bot").uuid(UUID(1, 1)).uuid(UUID(1, 1)).u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("you said: $text").toByteArray())
                    }

                    Msg.UUIDNameRequest -> {
                        val r = WireReader(p.body)
                        val n = r.u8()
                        val ids = List(n) { r.uuid() }
                        val w = WireWriter().u8(n)
                        for (id in ids) {
                            when (id) {
                                FRIEND -> w.uuid(id).str1("Friendly").str1("Pal")
                                OTHER_AVATAR -> w.uuid(id).str1("Visiting").str1("Avatar")
                                else -> w.uuid(id).str1("Unknown").str1("Resident")
                            }
                        }
                        send(Msg.UUIDNameReply, w.toByteArray())
                    }

                    Msg.AvatarPropertiesRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val who = r.uuid()
                        send(
                            Msg.AvatarPropertiesReply,
                            WireWriter().uuid(agent).uuid(who).uuid(UUID(9, 9)).uuid(UUID(0, 0)).uuid(UUID(0, 0))
                                .str2("About ${if (who == FRIEND) "Friendly Pal" else "this resident"}: I build mock regions.").str1("").str1("2009-03-04").str1("https://profiles.example/$who").bin1(byteArrayOf(0)).u32(0).toByteArray(),
                        )
                    }

                    Msg.TeleportLureRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        lureAccepted += r.uuid()
                    }

                    Msg.AcceptFriendship -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        friendshipAccepted += r.uuid()
                    }

                    Msg.DeclineFriendship -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        friendshipDeclined += r.uuid()
                    }

                    Msg.LinkInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val callbackId = r.u32()
                        val folderId = r.uuid()
                        val transactionId = r.uuid()
                        val oldItemId = r.uuid()
                        val assetType = r.s8()
                        val invType = r.s8()
                        val name = r.str1()
                        val description = r.str1()
                        if (replyToLinkInventoryItem) {
                            var linkId = UUID.randomUUID()
                            while (linkId == oldItemId || linkId == Messages.NULL_UUID) {
                                linkId = UUID.randomUUID()
                            }
                            val newLink = MockInventoryItemSpec(
                                id = linkId,
                                parentId = folderId,
                                name = name,
                                assetType = assetType,
                                invType = invType,
                                assetId = oldItemId,
                                desc = description,
                            )
                            extraFolderItems.compute(folderId) { _, existing ->
                                existing.orEmpty() + newLink
                            }
                            send(
                                Outgoing(
                                    Msg.UpdateCreateInventoryItem,
                                    WireWriter()
                                        .uuid(agent)
                                        .bool(true)
                                        .uuid(transactionId)
                                        .u8(1)
                                        .uuid(linkId)
                                        .uuid(folderId)
                                        .u32(callbackId)
                                        .uuid(agent)
                                        .uuid(agent)
                                        .uuid(Messages.NULL_UUID)
                                        .u32(0x7FFFFFFFL)
                                        .u32(0x7FFFFFFFL)
                                        .u32(0L)
                                        .u32(0L)
                                        .u32(0x7FFFFFFFL)
                                        .bool(false)
                                        .uuid(oldItemId)
                                        .u8(assetType and 0xFF)
                                        .u8(invType and 0xFF)
                                        .u32(0L)
                                        .u8(0)
                                        .s32(0)
                                        .str1(name)
                                        .str1(description)
                                        .s32(0)
                                        .u32(0L)
                                        .toByteArray(),
                                    true,
                                ),
                            )
                        }
                    }

                    Msg.UpdateInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        r.uuid() // TransactionID
                        val count = r.u8()
                        repeat(count) {
                            val itemId = r.uuid()
                            val folderId = r.uuid()
                            r.u32() // CallbackID
                            r.uuid() // CreatorID
                            r.uuid() // OwnerID
                            r.uuid() // GroupID
                            r.u32() // BaseMask
                            r.u32() // OwnerMask
                            r.u32() // GroupMask
                            r.u32() // EveryoneMask
                            r.u32() // NextOwnerMask
                            r.bool() // GroupOwned
                            r.uuid() // TransactionID
                            r.s8() // Type
                            r.s8() // InvType
                            r.u32() // Flags
                            r.u8() // SaleType
                            r.s32() // SalePrice
                            val name = r.str1()
                            val description = r.str1()
                            r.s32() // CreationDate
                            r.u32() // CRC
                            extraFolderItems.computeIfPresent(folderId) { _, existing ->
                                existing.map { spec ->
                                    if (spec.id == itemId) spec.copy(name = name, desc = description) else spec
                                }
                            }
                        }
                    }

                    Msg.RemoveInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val count = r.u8()
                        val removedIds = HashSet<UUID>(count)
                        repeat(count) { removedIds += r.uuid() }
                        for (folderId in extraFolderItems.keys.toList()) {
                            extraFolderItems.computeIfPresent(folderId) { _, existing ->
                                existing.filterNot { it.id in removedIds }
                            }
                        }
                    }

                    Msg.ObjectGrab -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val localId = r.u32()
                        r.vec3() // GrabOffset
                        val count = r.u8()
                        if (count > 0) {
                            val uv = r.vec3()
                            val st = r.vec3()
                            val face = r.s32()
                            val pos = r.vec3()
                            val normal = r.vec3()
                            val binormal = r.vec3()
                            touchesReceived += RecordedTouch(
                                isDeGrab = false,
                                localId = localId,
                                faceIndex = face,
                                position = Vec3(pos[0], pos[1], pos[2]),
                                uv = Vec3(uv[0], uv[1], uv[2]),
                                st = Vec3(st[0], st[1], st[2]),
                                normal = Vec3(normal[0], normal[1], normal[2]),
                                binormal = Vec3(binormal[0], binormal[1], binormal[2]),
                            )
                        }
                    }

                    Msg.ObjectGrabUpdate -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val objectId = r.uuid()
                        r.vec3() // GrabOffsetInitial
                        r.vec3() // GrabPosition
                        val timeSinceLast = r.u32()
                        val count = r.u8()
                        if (count > 0) {
                            val uv = r.vec3()
                            val st = r.vec3()
                            val face = r.s32()
                            val pos = r.vec3()
                            val normal = r.vec3()
                            val binormal = r.vec3()
                            touchesReceived += RecordedTouch(
                                isDeGrab = false,
                                localId = 0L,
                                faceIndex = face,
                                position = Vec3(pos[0], pos[1], pos[2]),
                                uv = Vec3(uv[0], uv[1], uv[2]),
                                st = Vec3(st[0], st[1], st[2]),
                                normal = Vec3(normal[0], normal[1], normal[2]),
                                binormal = Vec3(binormal[0], binormal[1], binormal[2]),
                                isUpdate = true,
                                objectId = objectId,
                                timeSinceLastMs = timeSinceLast,
                            )
                        }
                    }

                    Msg.ObjectDeGrab -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val localId = r.u32()
                        val count = r.u8()
                        if (count > 0) {
                            val uv = r.vec3()
                            val st = r.vec3()
                            val face = r.s32()
                            val pos = r.vec3()
                            val normal = r.vec3()
                            val binormal = r.vec3()
                            touchesReceived += RecordedTouch(
                                isDeGrab = true,
                                localId = localId,
                                faceIndex = face,
                                position = Vec3(pos[0], pos[1], pos[2]),
                                uv = Vec3(uv[0], uv[1], uv[2]),
                                st = Vec3(st[0], st[1], st[2]),
                                normal = Vec3(normal[0], normal[1], normal[2]),
                                binormal = Vec3(binormal[0], binormal[1], binormal[2]),
                            )
                        }
                    }

                    Msg.ObjectDetach -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val n = r.u8()
                        repeat(n) { detachedObjectsReceived += r.u32() }
                    }

                    Msg.ObjectSelect -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val n = r.u8()
                        val localIds = List(n) { r.u32() }
                        selectedObjectsReceived += localIds
                        sendObjectPropertiesFor(localIds)
                    }

                    Msg.ObjectDeselect -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val n = r.u8()
                        deselectedObjectsReceived += List(n) { r.u32() }
                    }

                    Msg.RequestPayPrice -> {
                        val r = WireReader(p.body)
                        val objectId = r.uuid()
                        val (defaultPrice, buttons) = payPriceConfigs[objectId] ?: (-2 to listOf(-2, -2, -2, -2))
                        val w = WireWriter().uuid(objectId).s32(defaultPrice).u8(buttons.size)
                        buttons.forEach { w.s32(it) }
                        send(Msg.PayPriceReply, w.toByteArray())
                    }

                    Msg.RequestObjectPropertiesFamily -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val reqFlags = r.u32()
                        val objectId = r.uuid()
                        val configured = objectMetadata[objectId]
                        val (ownerId, name, desc) = when {
                            configured != null -> configured

                            objectId.mostSignificantBits == 0x1234L -> {
                                val localId = objectId.leastSignificantBits
                                Triple(FRIEND, mockObjectName(localId), "Mock scripted prop #$localId")
                            }

                            else -> Triple(FRIEND, "Mock Vendor", "Scripted vendor")
                        }
                        val groupId = if (configured == null && objectId.mostSignificantBits == 0x1234L) GROUP_ID else UUID(0, 0)
                        val w = WireWriter()
                            .u32(reqFlags)
                            .uuid(objectId)
                            .uuid(ownerId)
                            .uuid(groupId)
                        repeat(5) { w.u32(0x7FFFFFFFL) }
                        w.s32(10).u8(0).s32(0).u32(0).uuid(ownerId).str1(name).str1(desc)
                        send(Msg.ObjectPropertiesFamily, w.toByteArray())
                    }

                    Msg.MoneyTransferRequest -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val sourceId = r.uuid()
                        val destId = r.uuid()
                        r.u8() // Flags
                        val amount = r.s32()
                        r.u8()
                        r.u8() // AggregatePermNextOwner, AggregatePermInventory
                        val txType = r.s32()
                        val desc = r.str1()
                        moneyTransfers += RecordedTransfer(sourceId, destId, amount, txType, desc)
                        val txId = UUID.randomUUID()
                        if (amount in 1..currentBalance) {
                            currentBalance -= amount
                            send(
                                Msg.MoneyBalanceReply,
                                WireWriter()
                                    .uuid(agent).uuid(txId).bool(true).s32(currentBalance).s32(0).s32(0)
                                    .str1("You paid L$$amount.")
                                    .s32(txType).uuid(sourceId).bool(false).uuid(destId).bool(false).s32(amount).str1(desc)
                                    .toByteArray(),
                            )
                        } else {
                            send(
                                Msg.MoneyBalanceReply,
                                WireWriter()
                                    .uuid(agent).uuid(txId).bool(false).s32(currentBalance).s32(0).s32(0)
                                    .str1("Insufficient funds")
                                    .s32(txType).uuid(sourceId).bool(false).uuid(destId).bool(false).s32(amount).str1(desc)
                                    .toByteArray(),
                            )
                        }
                    }

                    Msg.MoneyBalanceRequest -> send(Msg.MoneyBalanceReply, WireWriter().uuid(agent).uuid(UUID(0, 0)).bool(true).s32(currentBalance).s32(0).s32(0).str1("").s32(0).uuid(UUID(0, 0)).bool(false).uuid(UUID(0, 0)).bool(false).s32(0).str1("").toByteArray())

                    Msg.RemoveInventoryItem -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid() // AgentID, SessionID
                        val count = r.u8()
                        val removed = HashSet<UUID>(count)
                        repeat(count) { removed += r.uuid() }
                        if (removed.isNotEmpty()) {
                            for (folderId in extraFolderItems.keys.toList()) {
                                extraFolderItems.computeIfPresent(folderId) { _, existing ->
                                    existing.filterNot { it.id in removed }
                                }
                            }
                        }
                    }

                    Msg.AgentRequestSit -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        val targetId = r.uuid()
                        val off = r.vec3()
                        val offVec = Vec3(off[0], off[1], off[2])
                        pendingSitTargetId = targetId
                        sitRequestsReceived += targetId to offVec
                        val customProvider = sitResponseProvider
                        val response = if (customProvider != null) {
                            customProvider(targetId, offVec)
                        } else {
                            Incoming.AvatarSitResponse(
                                targetId = targetId,
                                autoPilot = false,
                                sitPosition = Vec3(0f, 0f, 0.55f),
                                sitRotation = Quat.IDENTITY,
                                cameraEyeOffset = Vec3.ZERO,
                                cameraAtOffset = Vec3.ZERO,
                                forceMouselook = false,
                            )
                        }
                        if (response != null) {
                            send(
                                Msg.AvatarSitResponse,
                                WireWriter()
                                    .uuid(response.targetId)
                                    .bool(response.autoPilot)
                                    .vec3(response.sitPosition.x, response.sitPosition.y, response.sitPosition.z)
                                    .quat(response.sitRotation.x, response.sitRotation.y, response.sitRotation.z)
                                    .vec3(response.cameraEyeOffset.x, response.cameraEyeOffset.y, response.cameraEyeOffset.z)
                                    .vec3(response.cameraAtOffset.x, response.cameraAtOffset.y, response.cameraAtOffset.z)
                                    .bool(response.forceMouselook)
                                    .toByteArray(),
                            )
                        }
                    }

                    Msg.AgentSit -> {
                        agentSitCount.incrementAndGet()
                        val target = pendingSitTargetId
                        val parentLocalId = if (target != null && target.mostSignificantBits == 0x1234L) target.leastSignificantBits else 1L
                        if (!deferAgentSitParenting) {
                            sendAvatarParentUpdate(parentLocalId)
                        }
                    }

                    Msg.AgentUpdate -> {
                        val r = WireReader(p.body)
                        r.uuid()
                        r.uuid()
                        r.bytes(12)
                        r.bytes(12) // BodyRotation, HeadRotation
                        r.u8() // State
                        r.vec3()
                        r.vec3()
                        r.vec3()
                        r.vec3() // CameraCenter + 3 axes
                        r.f32() // Far
                        val flags = r.u32()
                        if (flags != 0L) controlFlagsReceived += flags
                        if ((flags and AgentControl.SIT_ON_GROUND) != 0L && !ignoreSitOnGround && seatedOnLocalId == 0L && !groundSeated) {
                            groundSeated = true
                            sitOnGroundCount.incrementAndGet()
                            sendAvatarAnimations(listOf(AvatarAnimations.SIT_GROUND_IDS.first()))
                        }
                        if ((flags and AgentControl.STAND_UP) != 0L && (seatedOnLocalId != 0L || groundSeated)) {
                            standUpPacketsSeen.incrementAndGet()
                            if (droppedStandUpPackets.get() < dropInitialStandUpPackets) {
                                droppedStandUpPackets.incrementAndGet()
                                continue
                            }
                            val wasObjectSeated = seatedOnLocalId != 0L
                            val wasGroundSeated = groundSeated
                            standUpCount.incrementAndGet()
                            if (wasObjectSeated) {
                                seatedOnLocalId = 0L
                                pendingSitTargetId = null
                                send(
                                    Msg.ObjectUpdate,
                                    ObjectPackets.full(
                                        ObjectSpec(
                                            localId = 40,
                                            fullId = agent,
                                            parent = 0L,
                                            pcode = PCode.AVATAR,
                                            position = Vec3(122f, 122f, height(122f, 122f) + 1f),
                                            rotation = Quat.aroundZ(0.6f),
                                            scale = Vec3(0.45f, 0.6f, 1.9f),
                                        ),
                                    ),
                                )
                            }
                            if (wasGroundSeated && !holdGroundSitOnStandUp) {
                                groundSeated = false
                                sendAvatarAnimations(emptyList())
                            }
                        }
                    }

                    Msg.StartPingCheck -> {
                        val pingId = WireReader(p.body).u8()
                        send(Messages.completePingCheck(pingId), sender, extraDelayMs = uplinkDelayMs)
                    }

                    Msg.LogoutRequest -> send(Msg.LogoutReply, WireWriter().uuid(agent).uuid(session).u8(1).uuid(UUID(0, 0)).toByteArray(), sender)
                }
                _activityVersion.update { it + 1L }
            } catch (_: java.net.SocketTimeoutException) {
            } catch (_: java.io.IOException) {
                if (!running) return
            }
            // Move the orbiting object about ten times a second once the scenario has been sent.
            val now = System.currentTimeMillis()
            if (scenarioDone && now - lastOrbit > 100) {
                lastOrbit = now
                orbit += 0.12f
                val x = 128f + 8f * cos(orbit)
                val y = 128f + 8f * sin(orbit)
                send(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(ORBITER, Vec3(x, y, height(x, y) + 2.5f)))
                _activityVersion.update { it + 1L }
            }
        }
    }

    /** Push an `ObjectUpdate` for the connected agent with the given [parentLocalId]. */
    fun sendAvatarParentUpdate(parentLocalId: Long) {
        seatedOnLocalId = parentLocalId
        send(
            Msg.ObjectUpdate,
            ObjectPackets.full(
                ObjectSpec(
                    localId = 40,
                    fullId = agent,
                    parent = parentLocalId,
                    pcode = PCode.AVATAR,
                    position = Vec3(0f, 0f, 0.55f),
                    rotation = Quat.IDENTITY,
                    scale = Vec3(0.45f, 0.6f, 1.9f),
                ),
            ),
        )
    }

    /** Push an `AvatarAnimation` packet for the connected agent. */
    fun sendAvatarAnimations(animations: List<UUID>) {
        val w = WireWriter().uuid(agent).u8(animations.size)
        animations.forEachIndexed { idx, animId ->
            w.uuid(animId).s32(idx + 1)
        }
        w.u8(0).u8(0) // AnimationSourceList, PhysicalAvatarEventList
        send(Msg.AvatarAnimation, w.toByteArray())
    }

    @Volatile private var scenarioDone = false
    private val scenarioGeneration = java.util.concurrent.atomic.AtomicInteger()
    private val ORBITER = 20L

    private fun runScenario(
        region: MockRegionSpec = activeRegion,
        generation: Int = scenarioGeneration.get(),
        dest: java.net.SocketAddress? = client,
    ) {
        if (generation != scenarioGeneration.get()) return
        val gz = height(128f, 128f)
        send(Msg.AgentMovementComplete, WireWriter().uuid(agent).uuid(session).vec3(122f, 122f, height(122f, 122f) + 1f).vec3(1f, 0f, 0f).u64(region.regionHandle).u32(0).u16(0).toByteArray(), dest)
        val w = WireWriter().u32(0).u8(13).str1(region.name).uuid(UUID(2, 2)).bool(false).f32(WATER).f32(1f).uuid(UUID(3, 3))
        repeat(4) { w.uuid(UUID(0, 0)) }
        region.terrainDetailTextures.forEach { w.uuid(it) }
        listOf(16f, 16f, 18f, 18f).forEach { w.f32(it) }
        listOf(24f, 24f, 24f, 24f).forEach { w.f32(it) }
        send(Msg.RegionHandshake, w.toByteArray(), dest)
        send(Msg.OnlineNotification, WireWriter().u8(1).uuid(FRIEND).toByteArray(), dest)
        sleep(30)
        if (generation != scenarioGeneration.get()) return

        // Terrain: every patch, three to a packet.
        val patches = ArrayList<Triple<Int, Int, FloatArray>>()
        for (py in 0 until 16) for (px in 0 until 16) patches += Triple(px, py, FloatArray(256) { i -> height((px * 16 + i % 16).toFloat(), (py * 16 + i / 16).toFloat()) })
        for (chunk in patches.chunked(3)) {
            if (generation != scenarioGeneration.get()) return
            send(Msg.LayerData, WireWriter().u8(TerrainDecoder0.LAND).bin2(TerrainEncoder.layer(chunk)).toByteArray(), dest)
            sleep(2)
        }

        // Objects.
        val white = FaceSpec()
        fun at(x: Float, y: Float, lift: Float) = Vec3(x, y, height(x, y) + lift)
        val faceColors = (0 until 6).associateWith { FaceSpec(color = listOf(floatArrayOf(0.9f, 0.2f, 0.2f, 1f), floatArrayOf(0.2f, 0.8f, 0.3f, 1f), floatArrayOf(0.2f, 0.4f, 0.9f, 1f), floatArrayOf(0.95f, 0.85f, 0.2f, 1f), floatArrayOf(0.8f, 0.3f, 0.8f, 1f), floatArrayOf(0.2f, 0.85f, 0.85f, 1f))[it]) }
        val extraSpecs = region.extraTextureIds.mapIndexed { idx, texId ->
            ObjectSpec(
                localId = 60L + idx,
                position = at(120f + idx * 4f, 138f, 1.5f),
                scale = Vec3(2f, 2f, 2f),
                textureEntry = Wire.textureEntry(FaceSpec(texId)),
            )
        }
        val specs = listOf(
            ObjectSpec(1, position = at(134f, 126f, 1f), scale = Vec3(2f, 2f, 2f), textureEntry = Wire.textureEntry(white, faceColors)),
            ObjectSpec(2, position = at(134f, 132f, 1.5f), scale = Vec3(2f, 2f, 3f), params = PrimParams(profileCurve = 0), textureEntry = Wire.textureEntry(FaceSpec(region.checkerTextureId, repeatU = 2f, repeatV = 2f))),
            ObjectSpec(3, position = at(128f, 136f, 1.5f), scale = Vec3(3f, 3f, 3f), params = PrimParams(pathCurve = 0x20, profileCurve = 5), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.3f, 0.8f, 0.4f, 1f)))),
            ObjectSpec(4, position = at(122f, 134f, 1.5f), scale = Vec3(3f, 3f, 1f), params = PrimParams(pathCurve = 0x20, profileCurve = 0, pathScaleX = 1f, pathScaleY = 0.25f), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.3f, 0.45f, 0.95f, 1f)))),
            ObjectSpec(5, position = at(120f, 126f, 2f), scale = Vec3(2f, 2f, 4f), params = PrimParams(profileCurve = 1, profileHollow = 0.5f, twist = 0.5f), textureEntry = Wire.textureEntry(FaceSpec(region.plasmaTextureId))),
            ObjectSpec(6, position = at(126f, 120f, 1.5f), scale = Vec3(3f, 3f, 3f), sculpt = region.meshAssetId to 5, textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.9f, 0.5f, 0.2f, 1f)))),
            ObjectSpec(7, position = at(134f, 120f, 1.5f), scale = Vec3(3f, 3f, 3f), sculpt = region.sculptTextureId to 1, textureEntry = Wire.textureEntry(FaceSpec(region.plasmaTextureId))),
            ObjectSpec(8, position = at(128f, 128f, 0.2f), scale = Vec3(0.3f, 0.3f, 0.3f), particles = Wire.particleBlock(), textureEntry = Wire.textureEntry(white)),
            ObjectSpec(9, position = at(114f, 130f, 1f), scale = Vec3(2f, 2f, 2f), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.6f, 0.6f, 0.65f, 1f)))),
            ObjectSpec(10, parent = 9, position = Vec3(0f, 0f, 1.6f), scale = Vec3(1f, 1f, 1f), params = PrimParams(profileCurve = 2), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.9f, 0.3f, 0.3f, 0.6f)))),
            ObjectSpec(11, position = at(128f, 128f, 0.05f), scale = Vec3(40f, 40f, 0.1f), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.45f, 0.5f, 0.45f, 1f), fullbright = false))),
            ObjectSpec(ORBITER, position = at(136f, 128f, 2.5f), scale = Vec3(1f, 1f, 1f), params = PrimParams(pathCurve = 0x20, profileCurve = 5), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(1f, 0.9f, 0.2f, 1f), glow = 0.3f, fullbright = true))),
            ObjectSpec(50, position = at(118f, 128f, 1f), scale = Vec3(1f, 1f, 1f), sound = app.linkpoint.core.scene.ObjectSound(SOUND_TONE, 0.8f, app.linkpoint.core.scene.SoundFlags.LOOP, 0f), textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.9f, 0.8f, 0.2f, 1f)))),
            ObjectSpec(30, position = at(128f, 140f, 3f), scale = Vec3(2f, 2f, 2f), text = if (region.index == 0) "Mock sign" else "${region.name} sign", textureEntry = Wire.textureEntry(FaceSpec(color = floatArrayOf(0.95f, 0.95f, 0.95f, 1f)))),
            ObjectSpec(40, fullId = agent, pcode = PCode.AVATAR, position = at(122f, 122f, 1f), rotation = Quat.aroundZ(0.6f), scale = Vec3(0.45f, 0.6f, 1.9f)),
            ObjectSpec(41, fullId = OTHER_AVATAR, pcode = PCode.AVATAR, position = at(130f, 118f, 1f), scale = Vec3(0.45f, 0.6f, 1.9f)),
        ) + extraSpecs
        for ((i, s) in specs.withIndex()) {
            if (generation != scenarioGeneration.get()) return
            if (s.localId in setOf(8L, 9L, 10L)) send(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(s), dest) else send(Msg.ObjectUpdate, ObjectPackets.full(s), dest)
            sleep(3)
            if (i == 5) {
                // Announce one object by id only, as a simulator does for objects the viewer may have cached.
                send(Msg.ObjectUpdateCached, WireWriter().u64(0).u16(0).u8(1).u32(9999).u32(0).u32(0).toByteArray(), dest)
            }
        }
        if (generation != scenarioGeneration.get()) return
        // Nearby avatars as the simulator's coarse locations. As in real OpenSim, AgentData is parallel to Location and
        // includes "you" (our own slot is index 0); captured from a live OpenSim 0.9.3 packet.
        send(Msg.CoarseLocationUpdate, WireWriter().u8(2).u8(122).u8(122).u8(7).u8(130).u8(118).u8(7).u16(0).u16(-1 and 0xFFFF).u8(2).uuid(agent).uuid(OTHER_AVATAR).toByteArray(), dest)
        // A one-shot at the region centre: a chime from the speaker.
        send(Msg.SoundTrigger, WireWriter().uuid(SOUND_TONE).uuid(agent).uuid(UUID(9, 9)).uuid(UUID(0, 0)).u64(0).vec3(128f, 128f, gz + 1f).f32(1f).toByteArray(), dest)
        send(Msg.ChatFromSimulator, WireWriter().str1("Mock Bot").uuid(UUID(1, 1)).uuid(UUID(1, 1)).u8(1).u8(1).u8(1).vec3(0f, 0f, 0f).str2("Welcome to ${region.name} (ground $gz m)").toByteArray(), dest)
        if (generation == scenarioGeneration.get()) {
            scenarioDone = true
        }
    }

    private fun mockObjectName(localId: Long): String = when (localId) {
        1L -> "Mock Bench"
        2L -> "Checker Pillar"
        6L -> "Pyramid Shrine"
        30L -> "Mock Signpost"
        else -> "Mock Object #$localId"
    }

    private fun sendObjectPropertiesFor(localIds: List<Long>) {
        if (localIds.isEmpty()) return
        val w = WireWriter().u8(localIds.size.coerceAtMost(255))
        for (localId in localIds.take(255)) {
            val objId = UUID(0x1234, localId)
            w.uuid(objId)
                .uuid(FRIEND) // CreatorID
                .uuid(FRIEND) // OwnerID
                .uuid(GROUP_ID) // GroupID
                .u64(1_700_000_000_000_000L) // CreationDate
                .u32(0x7FFFFFFFL).u32(0x7FFFFFFFL).u32(0L).u32(0L).u32(0x0008E000L)
                .s32(10).u8(0).s32(0)
                .u8(0).u8(0).u8(0)
                .u32(0L).u16(0)
                .uuid(UUID(0, 0)).uuid(UUID(0, 0)).uuid(UUID(0, 0)).uuid(FRIEND)
                .str1(mockObjectName(localId))
                .str1("Mock scripted prop #$localId")
                .str1("Touch")
                .str1(if (localId == 1L) "Sit Here" else "Sit")
                .bin1(ByteArray(0))
        }
        send(Msg.ObjectProperties, w.toByteArray())
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) { }
    }

    override fun close() {
        running = false
        val _ = runCatching { udpDelayExecutor?.shutdownNow() }
        val _ = runCatching { udp.close() }
        val _ = runCatching { http.stop(0) }
    }
}

private object TerrainDecoder0 {
    const val LAND = 0x4C
}
