package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSelection
import app.linkpoint.core.env.KnownSkies
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Buddy
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.model.AvatarGroupEntry
import app.linkpoint.core.model.AvatarName
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.InMemoryMuteCacheStore
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.MeanCollisionEvent
import app.linkpoint.core.model.MeanCollisionType
import app.linkpoint.core.model.MediaPlayback
import app.linkpoint.core.model.MediaState
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelMedia
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.SetDisplayNameResult
import app.linkpoint.core.net.DisplayNameCache
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.MaterialWriter
import app.linkpoint.core.scene.MediaVersion
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrimSettings
import app.linkpoint.core.scene.WaterPrimTracker
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.core.tools.ParsedLandmarkAsset
import app.linkpoint.core.tools.PresenceAutoReplyPolicy
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class ViewerSessionResetTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun loginResult(
        sim: FakeSim,
        agentId: UUID = UUID.randomUUID(),
        seedCap: String = "",
        folders: List<InventoryFolder> = emptyList(),
        buddies: List<Buddy> = emptyList(),
    ) = LoginResult(
        agentId = agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 12345,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Test",
        lastName = "Resident",
        regionX = sim.gridX * 256,
        regionY = sim.gridY * 256,
        message = "",
        buddies = buddies,
        inventoryRootId = folders.firstOrNull()?.id?.toString(),
        inventorySkeleton = folders,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun sampleViewerTime() = ViewerTime(
        usecSinceStart = 1000L,
        secPerDay = 14400L,
        secPerYear = 14400L,
        sunDirection = floatArrayOf(0f, 0f, 1f),
        sunPhase = 0.5f,
        sunAngVelocity = floatArrayOf(0f, 0f, 0f),
        receivedAtMs = 500L,
    )

    private fun sampleParcel(ownerId: UUID) = ParcelInfo(
        localId = 3,
        name = "My Parcel",
        description = "",
        areaSqm = 512,
        ownerId = ownerId,
        maxPrims = 117,
        totalPrims = 12,
        musicUrl = "",
        mediaUrl = "",
    )

    private fun sampleParcelMedia(textureId: UUID) = ParcelMedia(
        url = "https://media.example/stream.mp4",
        mediaId = textureId,
        autoScale = true,
        type = "video/mp4",
        description = "Parcel stream",
        width = 640,
        height = 360,
        loop = true,
    )

    private fun sampleMediaImpl(objectId: UUID, faceIndex: Int = 0) = ObjectMediaPlayback.MediaImplState(
        objectId = objectId,
        faceIndex = faceIndex,
        mediaTextureId = UUID.randomUUID(),
        homeUrl = "https://media.example/home",
        currentUrl = "https://media.example/home",
        state = ObjectMediaPlayback.MediaPlaybackState.PLAYING,
        autoLoop = true,
        widthPx = 512,
        heightPx = 512,
        textureWidth = 512,
        textureHeight = 512,
    )

    private fun sampleMediaFrameEvent(objectId: UUID, faceIndex: Int = 0) = ObjectMediaPlayback.MediaFrameEvent(
        objectId = objectId,
        faceIndex = faceIndex,
        frame = ObjectMediaPlayback.MediaFrame(
            textureWidth = 2,
            textureHeight = 2,
            dirtyX = 0,
            dirtyY = 0,
            dirtyWidth = 1,
            dirtyHeight = 1,
            rgba = byteArrayOf(1, 2, 3, 4),
        ),
    )

    private fun sampleMeanCollision(perpetratorId: UUID) = MeanCollisionEvent(
        id = 7L,
        perpetratorId = perpetratorId,
        perpetratorName = "Bumper Resident",
        timeSeconds = 1_234L,
        magnitude = 5.0f,
        type = MeanCollisionType.BUMP,
        rawType = 1,
        receivedAtMs = 9_000L,
    )

    private fun seedMediaWaterAndCollisionState(
        session: ViewerSession,
        scope: CoroutineScope,
        objectId: UUID,
        perpetratorId: UUID,
    ): Job {
        getPrivateField<MutableStateFlow<ParcelMedia?>>(session, "_parcelMedia").value = sampleParcelMedia(objectId)
        getPrivateField<MutableStateFlow<MediaPlayback>>(session, "_mediaPlayback").value =
            MediaPlayback(state = MediaState.PLAYING, timeSeconds = 12.5f, loop = true)
        getPrivateField<ConcurrentHashMap<Pair<UUID, Int>, ObjectMediaPlayback.MediaImplState>>(session, "mediaImpls")[objectId to 0] =
            sampleMediaImpl(objectId, 0)
        assertTrue(session.submitMediaFrame(objectId, 0, sampleMediaFrameEvent(objectId, 0).frame))
        assertTrue(session.mediaFrameQueueBytesUsed > 0L)
        getPrivateField<ConcurrentHashMap<UUID, MediaVersion>>(session, "lastFetchedMediaVersion")[objectId] =
            MediaVersion(version = 3L, updateId = perpetratorId)
        getPrivateField<ConcurrentHashMap<UUID, Long>>(session, "mediaFetchCooldownUntil")[objectId] = 99_999L
        val mediaFetchJobs = getPrivateField<ConcurrentHashMap<UUID, Job>>(session, "mediaFetchJobs")
        val blocker = CompletableDeferred<Unit>()
        val activeJob = scope.launch(start = CoroutineStart.LAZY) {
            blocker.await()
        }
        mediaFetchJobs[objectId] = activeJob
        val _ = activeJob.invokeOnCompletion {
            val _ = mediaFetchJobs.remove(objectId, activeJob)
        }
        val _ = activeJob.start()
        getPrivateField<WaterPrimTracker>(session, "waterPrimTracker").markFetched(objectId)
        getPrivateField<MutableStateFlow<Map<UUID, WaterPrimSettings>>>(session, "_waterPrims").value =
            mapOf(objectId to WaterPrimSettings(wakeStrength = 1.5f))
        getPrivateField<MutableStateFlow<List<MeanCollisionEvent>>>(session, "_meanCollisions").value =
            listOf(sampleMeanCollision(perpetratorId))
        getPrivateField<ConcurrentHashMap<Pair<UUID, Int>, Long>>(session, "meanCollisionCooldowns")[perpetratorId to 1] = 10_000L
        return activeJob
    }

    private fun assertMediaWaterAndCollisionStateCleared(
        session: ViewerSession,
        mediaFetchJob: Job,
        objectId: UUID,
    ) {
        assertNull(session.parcelMedia.value)
        assertEquals(MediaPlayback(), session.mediaPlayback.value)
        assertTrue(session.mediaImplsSnapshot().isEmpty())
        assertTrue(getPrivateField<ArrayDeque<*>>(session, "mediaFrameQueue").isEmpty())
        assertEquals(0L, session.mediaFrameQueueBytesUsed)
        assertTrue(getPrivateField<ConcurrentHashMap<*, *>>(session, "lastFetchedMediaVersion").isEmpty())
        assertTrue(getPrivateField<ConcurrentHashMap<*, *>>(session, "mediaFetchCooldownUntil").isEmpty())
        assertTrue("Active media fetch job must be cancelled", mediaFetchJob.isCancelled)
        assertTrue(getPrivateField<ConcurrentHashMap<*, *>>(session, "mediaFetchJobs").isEmpty())
        assertFalse(getPrivateField<WaterPrimTracker>(session, "waterPrimTracker").isMarked(objectId))
        assertTrue(session.waterPrims.value.isEmpty())
        assertTrue(session.meanCollisions.value.isEmpty())
        assertTrue(getPrivateField<ConcurrentHashMap<*, *>>(session, "meanCollisionCooldowns").isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getPrivateField(target: Any, name: String): T {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }

    private fun setPrivateField(target: Any, name: String, value: Any?) {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    @Test
    fun setActiveGridWhenDisconnectedResetsEnvironmentTimeWaitsAndResidentState() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val muteStore = InMemoryMuteCacheStore()
        try {
            val session = ViewerSession(noHttp, scope, muteCacheStore = muteStore)
            val agentId = UUID.randomUUID()
            val peerId = UUID.randomUUID()
            val groupId = UUID.randomUUID()
            val favFolderId = UUID.randomUUID()
            val landmarkItemId = UUID.randomUUID()
            val objectId = UUID.randomUUID()

            // Seed persisted mutes in muteCacheStore to verify reset does not overwrite disk cache.
            val muteEntry = MuteEntry(type = MuteType.AGENT, id = peerId, name = "Muted Peer", flags = MuteFlags.DEFAULT)
            val rawMutes = MuteListCodec.format(listOf(muteEntry))
            muteStore.save(agentId, rawMutes, MuteListCodec.crc32(rawMutes))

            // Install fixed sky, then activate RLVa @setenv=n to ensure reset bypasses clearFixedEnvironment().
            val customSky = Env.normalizeSky(mapOf("ambient" to listOf(0.5, 0.25, 0.1)))
            session.setFixedEnvironment(customSky, Env.DEFAULT_WATER, KnownSkies.SUNSET)
            session.rlva.enabled = true
            val _ = session.rlva.processCommand(objectId, "Collar", "@setenv=n")
            assertFalse(session.rlva.canSetEnvironment())
            // Confirm clearFixedEnvironment is blocked by RLVa while setActiveGrid still resets it.
            session.clearFixedEnvironment()
            assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)

            // Populate viewerTime, profileWaits, setDisplayNameWait.
            getPrivateField<MutableStateFlow<ViewerTime?>>(session, "_viewerTime").value = sampleViewerTime()
            val profileWait = CompletableDeferred<Incoming.AvatarProperties>()
            getPrivateField<ConcurrentHashMap<UUID, CompletableDeferred<Incoming.AvatarProperties>>>(session, "profileWaits")[peerId] = profileWait
            val displayNameWait = CompletableDeferred<SetDisplayNameResult>()
            setPrivateField(session, "setDisplayNameWait", displayNameWait)

            // Populate inventory + indices + derived landmarks.
            val favFolder = InventoryFolder(id = favFolderId, parentId = null, name = "Favorites", typeDefault = 23, version = 1)
            val landmark = InventoryItem(
                id = landmarkItemId,
                parentId = favFolderId,
                name = "Home Landmark",
                assetType = 3,
                invType = 3,
                description = "",
                assetId = UUID.randomUUID(),
            )
            getPrivateField<HashMap<UUID, UUID>>(session, "itemParentIndex")[landmarkItemId] = favFolderId
            getPrivateField<HashMap<UUID, LinkedHashSet<UUID>>>(session, "folderChildrenIndex")[favFolderId] = linkedSetOf(UUID.randomUUID())
            getPrivateField<HashMap<UUID, UUID>>(session, "folderParentIndex")[favFolderId] = UUID.randomUUID()
            setPrivateField(session, "folderIndexDirty", false)
            getPrivateField<MutableStateFlow<InventoryState>>(session, "_inventory").value = InventoryState(
                rootId = favFolderId,
                folders = mapOf(favFolderId to favFolder),
                items = mapOf(favFolderId to listOf(landmark)),
                loaded = setOf(favFolderId),
            )
            assertEquals(1, session.favoriteLandmarks.value.size)
            assertEquals(1, session.allLandmarks.value.size)

            // Populate resident collections, names, mutes, chat, region, balance, parcel, offers, dialogs, scene, heightmap.
            getPrivateField<MutableStateFlow<List<Friend>>>(session, "_friends").value = listOf(Friend(peerId, "Peer Resident", true, 0, 0))
            getPrivateField<MutableStateFlow<List<GroupInfo>>>(session, "_groups").value = listOf(GroupInfo(groupId, "Test Group", true))
            getPrivateField<SynchronizedLruMap<UUID, String>>(session, "names")[peerId] = "Peer Resident"
            getPrivateField<MutableStateFlow<Map<UUID, String>>>(session, "_knownNames").value = mapOf(peerId to "Peer Resident")
            getPrivateField<MutableStateFlow<Map<UUID, AvatarName>>>(session, "_avatarNames").value = mapOf(peerId to AvatarName.fromLegacy(peerId, "Peer", "Resident", 10_000L))
            getPrivateField<MutableStateFlow<Map<UUID, List<AvatarGroupEntry>>>>(session, "_avatarGroups").value = mapOf(peerId to listOf(AvatarGroupEntry(groupId, "Test Group", "", UUID(0, 0))))
            val dnCache = getPrivateField<DisplayNameCache>(session, "displayNameCache")
            val _ = dnCache.seedFromLegacyName(peerId, "Peer", "Resident")
            assertNotNull(dnCache.getEvenIfExpired(peerId))
            getPrivateField<MutableStateFlow<List<MuteEntry>>>(session, "_muteList").value = listOf(muteEntry)
            getPrivateField<MutableStateFlow<Set<UUID>>>(session, "_mutedIds").value = setOf(peerId)
            getPrivateField<MutableStateFlow<List<ChatEntry>>>(session, "_chat").value = listOf(
                ChatEntry(id = 1L, kind = ChatKind.LOCAL, fromId = peerId, fromName = "Peer", text = "hello", timestampMs = 1_000L),
            )
            getPrivateField<MutableStateFlow<RegionInfo?>>(session, "_region").value = RegionInfo(name = "AgniSim", access = 21, handle = 1L)
            getPrivateField<MutableStateFlow<Int?>>(session, "_balance").value = 500
            getPrivateField<MutableStateFlow<ParcelInfo?>>(session, "_parcel").value = sampleParcel(agentId)
            getPrivateField<MutableStateFlow<List<PendingOffer>>>(session, "_offers").value = listOf(
                PendingOffer.Lure(id = UUID.randomUUID(), fromName = "Peer", text = "Join me", fromAgentId = peerId),
            )
            getPrivateField<MutableStateFlow<List<ScriptDialog>>>(session, "_dialogs").value = listOf(
                ScriptDialog(
                    objectId = objectId,
                    objectName = "Box",
                    ownerName = "Peer",
                    message = "Choose",
                    channel = 42,
                    imageId = UUID(0, 0),
                    buttons = listOf("OK"),
                    ownerId = peerId,
                ),
            )
            session.scene.putForTest(
                SimObject(localId = 10L, fullId = objectId, pcode = 9, position = Vec3(10f, 10f, 25f)),
            )
            session.heightmap.put(TerrainPatch(0, 0, FloatArray(256) { 21f }))
            assertEquals(1, session.heightmap.patchCount)

            val mediaFetchJob = seedMediaWaterAndCollisionState(session, scope, objectId, peerId)

            // Populate identity, voice agent id, pending material writes, and presence + auto-reply history.
            val staleSessionId = UUID.randomUUID()
            val staleSecureSessionId = UUID.randomUUID()
            setPrivateField(
                session,
                "login",
                LoginResult(
                    agentId = agentId.toString(),
                    sessionId = staleSessionId.toString(),
                    secureSessionId = staleSecureSessionId.toString(),
                    circuitCode = 99,
                    simIp = "127.0.0.1",
                    simPort = 9000,
                    seedCapability = "",
                    firstName = "Stale",
                    lastName = "Resident",
                    regionX = 0,
                    regionY = 0,
                    message = "",
                    buddies = emptyList(),
                    inventoryRootId = null,
                    mfaHash = null,
                    raw = emptyMap(),
                ),
            )
            setPrivateField(session, "agentIdBacking", agentId)
            setPrivateField(session, "sessionIdBacking", staleSessionId)
            setPrivateField(session, "secureSessionId", staleSecureSessionId)
            session.voice.localAgentId = agentId
            val materialWriter = getPrivateField<MaterialWriter>(session, "materialWriter")
            assertTrue(materialWriter.queueModify(objectId, 0, """{"materials":[{}]}"""))
            setPrivateField(session, "materialEditInFlight", true)
            assertEquals(1, session.materialUpdatesPending)
            val customAway = "Custom away note"
            val customBusy = "Custom busy note"
            session.updatePresenceConfig(
                PresenceConfig(
                    status = PresenceStatus.AWAY,
                    awayMessage = customAway,
                    busyMessage = customBusy,
                    busyAutoDeclineTp = false,
                    busyAutoDeclineInventory = false,
                ),
            )
            val autoReplyPolicy = getPrivateField<PresenceAutoReplyPolicy>(session, "presenceAutoReplyPolicy")
            assertEquals(
                customAway,
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value,
                    senderId = peerId,
                    selfId = agentId,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 1_000L,
                )?.message,
            )
            assertNull(
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value,
                    senderId = peerId,
                    selfId = agentId,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 2_000L,
                ),
            )

            // Switch grid while disconnected -> full resetSessionState().
            session.setActiveGrid(Grid.OSGRID)

            assertNull(session.selfId)
            assertNull(session.selfName)
            assertNull(getPrivateField<Any?>(session, "login"))
            assertNull(getPrivateField<UUID?>(session, "agentIdBacking"))
            assertNull(getPrivateField<UUID?>(session, "sessionIdBacking"))
            assertEquals(Messages.NULL_UUID, getPrivateField<UUID>(session, "secureSessionId"))
            assertNull(session.voice.localAgentId)
            assertEquals(0, session.materialUpdatesPending)
            assertFalse(getPrivateField<Boolean>(session, "materialEditInFlight"))
            assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
            assertEquals(customAway, session.presenceConfig.value.awayMessage)
            assertEquals(customBusy, session.presenceConfig.value.busyMessage)
            assertFalse(session.presenceConfig.value.busyAutoDeclineTp)
            assertFalse(session.presenceConfig.value.busyAutoDeclineInventory)
            assertEquals(
                customAway,
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value.copy(status = PresenceStatus.AWAY),
                    senderId = peerId,
                    selfId = agentId,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 2_500L,
                )?.message,
            )

            assertSame(RegionEnvironment.FALLBACK, session.environment.value)
            assertEquals(EnvironmentSelection.REGION, session.environmentSelection.value)
            assertNull(session.fixedSkyAssetId.value)
            assertNull(session.viewerTime.value)
            assertTrue(profileWait.isCancelled)
            assertTrue(getPrivateField<ConcurrentHashMap<*, *>>(session, "profileWaits").isEmpty())
            assertTrue(displayNameWait.isCancelled)
            assertNull(getPrivateField<Any?>(session, "setDisplayNameWait"))

            assertEquals(InventoryState(), session.inventory.value)
            assertTrue(session.favoriteLandmarks.value.isEmpty())
            assertTrue(session.allLandmarks.value.isEmpty())
            assertTrue(getPrivateField<HashMap<*, *>>(session, "itemParentIndex").isEmpty())
            assertTrue(getPrivateField<HashMap<*, *>>(session, "folderChildrenIndex").isEmpty())
            assertTrue(getPrivateField<HashMap<*, *>>(session, "folderParentIndex").isEmpty())
            assertTrue(getPrivateField<Boolean>(session, "folderIndexDirty"))

            assertTrue(session.friends.value.isEmpty())
            assertTrue(session.groups.value.isEmpty())
            assertTrue(session.knownNames.value.isEmpty())
            assertTrue(session.avatarNames.value.isEmpty())
            assertTrue(session.avatarGroups.value.isEmpty())
            assertTrue(dnCache.snapshot().isEmpty())
            assertTrue(session.muteList.value.isEmpty())
            assertTrue(session.mutedIds.value.isEmpty())
            // Persisted muteCacheStore on disk must remain untouched.
            assertEquals(1, muteStore.load(agentId)?.entries?.size)

            assertTrue(session.chat.value.isEmpty())
            assertNull(session.region.value)
            assertNull(session.balance.value)
            assertNull(session.parcel.value)
            assertTrue(session.offers.value.isEmpty())
            assertTrue(session.dialogs.value.isEmpty())
            assertNull(session.scene.get(10L))
            assertEquals(0, session.heightmap.patchCount)
            assertMediaWaterAndCollisionStateCleared(session, mediaFetchJob, objectId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun teardownClearsEnvironmentTimeProfileWaitsAndResidentStateWithoutOverwritingMuteCache() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val muteStore = InMemoryMuteCacheStore()
        val sim = FakeSim("TeardownSim")
        try {
            val agentId = UUID.randomUUID()
            val peerId = UUID.randomUUID()
            val groupId = UUID.randomUUID()
            val favFolderId = UUID.randomUUID()
            val landmarkItemId = UUID.randomUUID()
            val muteEntry = MuteEntry(type = MuteType.AGENT, id = peerId, name = "Blocked Resident", flags = MuteFlags.DEFAULT)
            val rawMutes = MuteListCodec.format(listOf(muteEntry))
            muteStore.save(agentId, rawMutes, MuteListCodec.crc32(rawMutes))

            val session = ViewerSession(
                http = noHttp,
                scope = scope,
                muteCacheStore = muteStore,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val favFolder = InventoryFolder(id = favFolderId, parentId = null, name = "Favorites", typeDefault = 23, version = 1)
            session.connect(
                loginResult(
                    sim = sim,
                    agentId = agentId,
                    folders = listOf(favFolder),
                    buddies = listOf(Buddy(peerId.toString(), 0, 0)),
                ),
                grid = Grid.AGNI,
            )
            val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

            // Install fixed sky, seed viewerTime, start an in-flight profile request, populate resident state.
            val customSky = Env.normalizeSky(mapOf("ambient" to listOf(0.2, 0.3, 0.4)))
            session.setFixedEnvironment(customSky, Env.DEFAULT_WATER, KnownSkies.MIDNIGHT)
            getPrivateField<MutableStateFlow<ViewerTime?>>(session, "_viewerTime").value = sampleViewerTime()

            val profileRequestSeen = async {
                withTimeout(5_000L) {
                    sim.inboundPackets.first { it.first == Msg.AvatarPropertiesRequest }
                }
            }
            val profileJob = async { session.requestProfile(peerId) }
            val _ = profileRequestSeen.await()
            val profileWaits = getPrivateField<ConcurrentHashMap<UUID, CompletableDeferred<Incoming.AvatarProperties>>>(session, "profileWaits")
            assertTrue(profileWaits.containsKey(peerId))

            session.appendSystemMessage("Live chat line before logout")
            getPrivateField<MutableStateFlow<Int?>>(session, "_balance").value = 1234
            getPrivateField<MutableStateFlow<List<GroupInfo>>>(session, "_groups").value = listOf(GroupInfo(groupId, "G", true))
            getPrivateField<MutableStateFlow<ParcelInfo?>>(session, "_parcel").value = sampleParcel(agentId)
            getPrivateField<MutableStateFlow<List<PendingOffer>>>(session, "_offers").value = listOf(
                PendingOffer.Lure(id = UUID.randomUUID(), fromName = "Peer", text = "Come here", fromAgentId = peerId),
            )
            getPrivateField<MutableStateFlow<List<ScriptDialog>>>(session, "_dialogs").value = listOf(
                ScriptDialog(
                    objectId = UUID.randomUUID(),
                    objectName = "Vendor",
                    ownerName = "Peer",
                    message = "Buy?",
                    channel = 9,
                    imageId = UUID(0, 0),
                    buttons = listOf("Yes"),
                    ownerId = peerId,
                ),
            )
            getPrivateField<MutableStateFlow<InventoryState>>(session, "_inventory").value = InventoryState(
                rootId = favFolderId,
                folders = mapOf(favFolderId to favFolder),
                items = mapOf(
                    favFolderId to listOf(
                        InventoryItem(
                            id = landmarkItemId,
                            parentId = favFolderId,
                            name = "Fav",
                            assetType = 3,
                            invType = 3,
                            description = "",
                            assetId = UUID.randomUUID(),
                        ),
                    ),
                ),
                loaded = setOf(favFolderId),
            )
            val dnCache = getPrivateField<DisplayNameCache>(session, "displayNameCache")
            val _ = dnCache.seedFromLegacyName(peerId, "Blocked", "Resident")
            session.scene.putForTest(SimObject(localId = 42L, fullId = UUID.randomUUID(), pcode = 9, position = Vec3(5f, 5f, 22f)))
            session.heightmap.put(TerrainPatch(0, 0, FloatArray(256) { 20f }))

            val mediaObjectId = UUID.randomUUID()
            val mediaFetchJob = seedMediaWaterAndCollisionState(session, scope, mediaObjectId, peerId)
            val landmarkAssetId = UUID.randomUUID()
            getPrivateField<SynchronizedLruMap<UUID, ParsedLandmarkAsset>>(session, "landmarkAssetCache")[landmarkAssetId] =
                ParsedLandmarkAsset(regionId = UUID.randomUUID(), localX = 128, localY = 128, localZ = 25, regionHandle = 1L)

            assertEquals(agentId, session.selfId)
            assertEquals("Test Resident", session.selfName)
            assertEquals(agentId, session.voice.localAgentId)
            assertTrue(session.queueFaceMaterialApply(UUID.randomUUID(), 0, UUID.randomUUID()))
            assertEquals(1, session.materialUpdatesPending)
            val customAway = "Stepped away on Agni"
            val customBusy = "Busy building"
            session.updatePresenceConfig(
                PresenceConfig(
                    status = PresenceStatus.AWAY,
                    awayMessage = customAway,
                    busyMessage = customBusy,
                ),
            )
            val autoReplyPolicy = getPrivateField<PresenceAutoReplyPolicy>(session, "presenceAutoReplyPolicy")
            assertEquals(
                customAway,
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value,
                    senderId = peerId,
                    selfId = agentId,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 10_000L,
                )?.message,
            )

            assertEquals(1, session.muteList.value.size)
            assertEquals(1, session.favoriteLandmarks.value.size)

            // Logout triggers teardown().
            session.logout()
            val _ = session.state.awaitState(what = "DISCONNECTED") { it == ConnectionState.DISCONNECTED }

            // In-flight profile request must be cancelled promptly rather than hanging for 15s.
            val profileResult = withTimeout(2_000L) { runCatching { profileJob.await() } }
            assertTrue("profileJob should be cancelled or return null", profileResult.isFailure || profileResult.getOrNull() == null)
            assertTrue(profileWaits.isEmpty())

            assertNull(session.selfId)
            assertNull(session.selfName)
            assertNull(getPrivateField<Any?>(session, "login"))
            assertNull(getPrivateField<UUID?>(session, "agentIdBacking"))
            assertNull(getPrivateField<UUID?>(session, "sessionIdBacking"))
            assertEquals(Messages.NULL_UUID, getPrivateField<UUID>(session, "secureSessionId"))
            assertNull(session.voice.localAgentId)
            assertEquals(0, session.materialUpdatesPending)
            assertFalse(getPrivateField<Boolean>(session, "materialEditInFlight"))
            assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
            assertEquals(customAway, session.presenceConfig.value.awayMessage)
            assertEquals(customBusy, session.presenceConfig.value.busyMessage)
            assertEquals(
                customAway,
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value.copy(status = PresenceStatus.AWAY),
                    senderId = peerId,
                    selfId = agentId,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 11_000L,
                )?.message,
            )

            assertSame(RegionEnvironment.FALLBACK, session.environment.value)
            assertEquals(EnvironmentSelection.REGION, session.environmentSelection.value)
            assertNull(session.fixedSkyAssetId.value)
            assertNull(session.viewerTime.value)
            assertTrue(session.chat.value.isEmpty())
            assertEquals(InventoryState(), session.inventory.value)
            assertTrue(session.favoriteLandmarks.value.isEmpty())
            assertTrue(session.allLandmarks.value.isEmpty())
            assertTrue(session.friends.value.isEmpty())
            assertTrue(session.groups.value.isEmpty())
            assertTrue(session.knownNames.value.isEmpty())
            assertTrue(session.avatarNames.value.isEmpty())
            assertTrue(session.avatarGroups.value.isEmpty())
            assertTrue(dnCache.snapshot().isEmpty())
            assertTrue(session.muteList.value.isEmpty())
            assertTrue(session.mutedIds.value.isEmpty())
            assertEquals("muteCacheStore must not be overwritten on logout", 1, muteStore.load(agentId)?.entries?.size)
            assertNull(session.region.value)
            assertNull(session.balance.value)
            assertNull(session.parcel.value)
            assertTrue(session.offers.value.isEmpty())
            assertTrue(session.dialogs.value.isEmpty())
            assertNull(session.scene.get(42L))
            assertEquals(0, session.heightmap.patchCount)
            assertMediaWaterAndCollisionStateCleared(session, mediaFetchJob, mediaObjectId)
            assertNull(getPrivateField<SynchronizedLruMap<UUID, ParsedLandmarkAsset>>(session, "landmarkAssetCache")[landmarkAssetId])
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun connectResetsFixedSkyViewerTimeAndProfileWaitsSoNewGridEnvironmentApplies() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = FakeSim("GridBSim")
        val envLlsdXml = Llsd.toXml(
            mapOf(
                "environment" to mapOf(
                    "day_length" to 14400,
                    "day_offset" to 0,
                    "day_asset" to UUID.randomUUID(),
                    "day_name" to "GridB Day",
                ),
            ),
        ).toByteArray(Charsets.UTF_8)
        val http = FakeHttp { url, _ ->
            when {
                url == "https://grid-b.example/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("ExtEnvironment" to "https://grid-b.example/ext-env")).toByteArray(Charsets.UTF_8),
                )

                url.startsWith("https://grid-b.example/ext-env") -> HttpResponse(200, envLlsdXml)

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        try {
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            val staleSky = Env.normalizeSky(mapOf("ambient" to listOf(0.8, 0.1, 0.1)))
            session.setFixedEnvironment(staleSky, Env.DEFAULT_WATER, KnownSkies.SUNRISE)
            getPrivateField<MutableStateFlow<ViewerTime?>>(session, "_viewerTime").value = sampleViewerTime()
            val staleWait = CompletableDeferred<Incoming.AvatarProperties>()
            getPrivateField<ConcurrentHashMap<UUID, CompletableDeferred<Incoming.AvatarProperties>>>(session, "profileWaits")[UUID.randomUUID()] = staleWait
            val materialWriter = getPrivateField<MaterialWriter>(session, "materialWriter")
            assertTrue(materialWriter.queueModify(UUID.randomUUID(), 0, """{"materials":[{}]}"""))
            setPrivateField(session, "materialEditInFlight", true)
            val customAway = "Back soon"
            val customBusy = "Do not disturb"
            session.updatePresenceConfig(
                PresenceConfig(
                    status = PresenceStatus.BUSY,
                    awayMessage = customAway,
                    busyMessage = customBusy,
                ),
            )
            val peerId = UUID.randomUUID()
            val autoReplyPolicy = getPrivateField<PresenceAutoReplyPolicy>(session, "presenceAutoReplyPolicy")
            assertEquals(
                customBusy,
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value,
                    senderId = peerId,
                    selfId = null,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 5_000L,
                )?.message,
            )

            session.connect(loginResult(sim = sim, seedCap = "https://grid-b.example/seed"), grid = Grid.OSGRID)
            val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

            assertEquals(EnvironmentSelection.REGION, session.environmentSelection.value)
            assertNull(session.fixedSkyAssetId.value)
            assertFalse(session.environment.value.isFixed)
            assertNull(session.viewerTime.value)
            assertTrue(staleWait.isCancelled)
            assertTrue(getPrivateField<ConcurrentHashMap<*, *>>(session, "profileWaits").isEmpty())
            assertEquals(0, session.materialUpdatesPending)
            assertFalse(getPrivateField<Boolean>(session, "materialEditInFlight"))
            assertEquals(PresenceStatus.ONLINE, session.presenceConfig.value.status)
            assertEquals(customAway, session.presenceConfig.value.awayMessage)
            assertEquals(customBusy, session.presenceConfig.value.busyMessage)
            assertEquals(
                customBusy,
                autoReplyPolicy.evaluateReply(
                    config = session.presenceConfig.value.copy(status = PresenceStatus.BUSY),
                    senderId = peerId,
                    selfId = session.selfId,
                    fromGroup = false,
                    isStandardAgentIm = true,
                    nowMs = 6_000L,
                )?.message,
            )

            session.logout()
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun intraSessionStartCapsPreservesFixedSkyAcrossRegionChanges() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = FakeSim("RegionOne")
        val envFetched = CompletableDeferred<Unit>()
        val envLlsdXml = Llsd.toXml(
            mapOf(
                "environment" to mapOf(
                    "day_length" to 14400,
                    "day_offset" to 0,
                    "day_asset" to UUID.randomUUID(),
                    "day_name" to "RegionTwo Day",
                ),
            ),
        ).toByteArray(Charsets.UTF_8)
        val http = FakeHttp { url, _ ->
            when {
                url == "https://grid-a.example/seed-2" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("ExtEnvironment" to "https://grid-a.example/ext-env-2")).toByteArray(Charsets.UTF_8),
                )

                url.startsWith("https://grid-a.example/ext-env-2") -> {
                    val _ = envFetched.complete(Unit)
                    HttpResponse(200, envLlsdXml)
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        try {
            val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.connect(loginResult(sim = sim), grid = Grid.AGNI)
            val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

            val fixedSky = Env.normalizeSky(mapOf("ambient" to listOf(0.33, 0.44, 0.55)))
            session.setFixedEnvironment(fixedSky, Env.DEFAULT_WATER, KnownSkies.MIDDAY)
            assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)
            assertEquals(KnownSkies.MIDDAY, session.fixedSkyAssetId.value)

            // Simulate an intra-session region change calling startCaps with a new region seed.
            val startCaps = ViewerSession::class.java.getDeclaredMethod(
                "startCaps",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            startCaps.isAccessible = true
            val _ = startCaps.invoke(session, "https://grid-a.example/seed-2", false, false)

            withTimeout(5_000L) { envFetched.await() }
            // Fixed sky must remain active across same-session region changes.
            assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)
            assertTrue(session.environment.value.isFixed)
            assertSame(fixedSky, session.environment.value.sample(0.0).sky)
            assertEquals(KnownSkies.MIDDAY, session.fixedSkyAssetId.value)

            session.logout()
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun clearLandmarkAssetCacheClearsCachedEntries() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            val assetId = UUID.randomUUID()
            val cache = getPrivateField<SynchronizedLruMap<UUID, ParsedLandmarkAsset>>(session, "landmarkAssetCache")
            cache[assetId] = ParsedLandmarkAsset(
                regionId = UUID.randomUUID(),
                localX = 64,
                localY = 96,
                localZ = 30,
                regionHandle = 123456L,
            )
            assertNotNull(cache[assetId])

            session.clearLandmarkAssetCache()

            assertNull(cache[assetId])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun followOwnAvatarWhenDisconnectedDoesNotThrow() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            assertNull(session.selfId)
            session.followOwnAvatar()
            assertNull(session.selfId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun dispatchObjectUpdateWhenDisconnectedDoesNotThrow() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            assertNull(session.selfId)
            val body = ObjectPackets.full(
                ObjectSpec(
                    localId = 101L,
                    position = Vec3(10f, 20f, 30f),
                    text = "\u2800",
                ),
            )
            session.dispatchMessageForTest(Received(Msg.ObjectUpdate, body))
            assertNotNull(session.scene.get(101L))
            assertNull(session.selfId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun followOwnAvatarAndObjectUpdateDispatchWhenDisconnectedDoNotThrow() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = createTestViewerSession(noHttp, scope)
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertNull(session.selfId)

            val objectId = UUID.randomUUID()
            session.scene.putForTest(
                SimObject(localId = 100L, fullId = objectId, pcode = 9, position = Vec3(128f, 128f, 25f)),
            )
            session.followOwnAvatar()

            val updateId = UUID.randomUUID()
            val packet = Received(
                id = Msg.ObjectUpdate,
                body = ObjectPackets.full(
                    ObjectSpec(
                        localId = 101L,
                        fullId = updateId,
                        position = Vec3(130f, 128f, 26f),
                    ),
                ),
            )
            session.dispatchMessageForTest(packet)

            assertNotNull(session.scene.get(101L))
            assertEquals(updateId, session.scene.get(101L)?.fullId)
            assertNull(session.selfId)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelConnectionDuringActiveFakeSimObjectUpdatesCompletesWithoutUncaughtExceptions() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, throwable ->
            val _ = uncaught.add(throwable)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val sim = FakeSim("TeardownRaceSim")
        try {
            val session = ViewerSession(
                http = noHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            repeat(5) { cycle ->
                session.connect(loginResult(sim = sim), grid = Grid.AGNI)
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                val streamJob = launch(Dispatchers.IO) {
                    var idx = 0
                    while (isActive) {
                        val body = ObjectPackets.full(
                            ObjectSpec(
                                localId = 1000L + cycle * 100L + (idx++ % 50),
                                position = Vec3(10f + (idx % 10), 20f, 30f),
                            ),
                        )
                        sim.inject(Outgoing(Msg.ObjectUpdate, body, reliable = false))
                        delay(1L)
                    }
                }
                delay(15L)
                session.cancelConnection()
                streamJob.cancelAndJoin()
                val _ = session.state.awaitState(what = "DISCONNECTED") { it == ConnectionState.DISCONNECTED }
                assertNull(session.selfId)
            }
            assertTrue(
                "Expected no uncaught exceptions during cancelConnection race, but saw: $uncaught",
                uncaught.isEmpty(),
            )
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun cancelConnectionDuringActiveObjectUpdatesCompletesWithoutUncaughtExceptions() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, throwable ->
            val _ = uncaught.add(throwable)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val sim = FakeSim("TeardownRaceAvatarSim")
        try {
            val session = ViewerSession(
                http = noHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            repeat(5) { round ->
                val agentId = UUID.randomUUID()
                session.connect(loginResult(sim = sim, agentId = agentId), grid = Grid.AGNI)
                val _ = session.state.awaitState(what = "CONNECTED (round $round)") { it == ConnectionState.CONNECTED }

                val avatarLocalId = 700L + round * 10L
                val firstUpdateApplied = CompletableDeferred<Unit>()
                val injector = launch(Dispatchers.Default) {
                    var step = 0
                    while (isActive) {
                        val x = 120f + (step % 16) * 0.25f
                        val avatarPacket = ObjectPackets.full(
                            ObjectSpec(
                                localId = avatarLocalId,
                                fullId = agentId,
                                pcode = PCode.AVATAR,
                                position = Vec3(x, 128f, 25f),
                            ),
                        )
                        sim.inject(Outgoing(Msg.ObjectUpdate, avatarPacket, false))
                        if (session.scene.get(avatarLocalId) != null) {
                            val _ = firstUpdateApplied.complete(Unit)
                        }
                        step++
                        delay(1L)
                    }
                }

                try {
                    withTimeout(3_000L) { firstUpdateApplied.await() }
                    session.cancelConnection()
                    val _ = session.state.awaitState(what = "DISCONNECTED (round $round)") {
                        it == ConnectionState.DISCONNECTED
                    }
                } finally {
                    injector.cancelAndJoin()
                }

                assertNull(session.selfId)
                assertNull(getPrivateField<UUID?>(session, "agentIdBacking"))
                assertNull(getPrivateField<UUID?>(session, "sessionIdBacking"))
            }
            assertTrue(
                "Expected no uncaught coroutine exceptions during teardown, got: ${uncaught.joinToString { it.stackTraceToString() }}",
                uncaught.isEmpty(),
            )
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun cancelConnectionDuringActiveAvatarAndPrimObjectUpdatesCompletesWithoutUncaughtExceptions() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, throwable ->
            val _ = uncaught.add(throwable)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val sim = FakeSim("CancelRaceSim")
        try {
            val agentId = UUID.randomUUID()
            val session = createTestViewerSession(
                http = noHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            session.connect(loginResult(sim = sim, agentId = agentId), grid = Grid.AGNI)
            val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

            val firstUpdateApplied = CompletableDeferred<Unit>()
            val collectorJob = scope.launch {
                session.agentPosition.first { pos -> pos != null && pos.x >= 131f }
                val _ = firstUpdateApplied.complete(Unit)
            }

            val producerJob = scope.launch {
                var step = 0
                while (isActive && step < 200) {
                    val avatarSpec = ObjectSpec(
                        localId = 1L,
                        fullId = agentId,
                        pcode = 47,
                        position = Vec3(131f + (step % 5) * 0.1f, 128f, 25f),
                    )
                    sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(avatarSpec), reliable = false))
                    val primSpec = ObjectSpec(
                        localId = 200L + (step % 16),
                        fullId = UUID(0x200L, step.toLong()),
                        position = Vec3(132f, 128f, 25f),
                    )
                    sim.inject(Outgoing(Msg.ObjectUpdate, ObjectPackets.full(primSpec), reliable = false))
                    step++
                    yield()
                }
            }

            withTimeout(5_000L) { firstUpdateApplied.await() }
            session.cancelConnection()
            producerJob.cancel()
            producerJob.join()
            collectorJob.cancel()
            collectorJob.join()

            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertNull(session.selfId)
            assertTrue(
                "Expected no uncaught exceptions during cancelConnection, got: ${uncaught.map { it.stackTraceToString() }}",
                uncaught.isEmpty(),
            )
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun disconnectedPauseThrottleUpdateAndRebindCallsDoNotThrow() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            val sendThrottle = ViewerSession::class.java.getDeclaredMethod("sendActiveThrottleToAllCircuits").apply {
                isAccessible = true
            }
            val sendAgentUpdate = ViewerSession::class.java.getDeclaredMethod("sendAgentUpdate", Boolean::class.javaPrimitiveType).apply {
                isAccessible = true
            }
            val syncPause = ViewerSession::class.java.getDeclaredMethod("syncAgentPauseOnConnected").apply {
                isAccessible = true
            }

            // Fully disconnected state.
            session.setForeground(false)
            session.setForeground(true)
            val _ = sendThrottle.invoke(session)
            val _ = sendAgentUpdate.invoke(session, false)
            val _ = sendAgentUpdate.invoke(session, true)
            val _ = syncPause.invoke(session)
            assertFalse(session.rebindActiveTransport())

            // Simulate the mid-teardown window where _state is still CONNECTED and _agentPaused is true,
            // but identity backing fields have already been cleared to null.
            getPrivateField<MutableStateFlow<ConnectionState>>(session, "_state").value = ConnectionState.CONNECTED
            getPrivateField<MutableStateFlow<Boolean>>(session, "_agentPaused").value = true
            setPrivateField(session, "agentIdBacking", null)
            setPrivateField(session, "sessionIdBacking", null)

            session.setForeground(true)
            session.setForeground(false)
            val _ = sendThrottle.invoke(session)
            val _ = sendAgentUpdate.invoke(session, true)
            val _ = syncPause.invoke(session)
            assertFalse(session.rebindActiveTransport())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelConnectionRacingWithRebindActiveTransportCompletesWithoutUncaughtExceptions() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, throwable ->
            val _ = uncaught.add(throwable)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val sim = FakeSim("TeardownRaceRebindSim")
        try {
            val session = ViewerSession(
                http = noHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            repeat(5) { round ->
                session.connect(loginResult(sim = sim), grid = Grid.AGNI)
                val _ = session.state.awaitState(what = "CONNECTED (round $round)") { it == ConnectionState.CONNECTED }

                val rebindStarted = CompletableDeferred<Unit>()
                val rebindJob = launch(Dispatchers.Default) {
                    val _ = rebindStarted.complete(Unit)
                    while (isActive) {
                        val _ = session.rebindActiveTransport()
                        delay(1L)
                    }
                }
                try {
                    withTimeout(3_000L) { rebindStarted.await() }
                    delay(5L)
                    session.cancelConnection()
                    val _ = session.state.awaitState(what = "DISCONNECTED (round $round)") {
                        it == ConnectionState.DISCONNECTED
                    }
                } finally {
                    rebindJob.cancelAndJoin()
                }

                assertNull(session.selfId)
                assertNull(getPrivateField<UUID?>(session, "agentIdBacking"))
                assertNull(getPrivateField<UUID?>(session, "sessionIdBacking"))
            }
            assertTrue(
                "Expected no uncaught coroutine exceptions during rebind/teardown race, got: ${uncaught.joinToString { it.stackTraceToString() }}",
                uncaught.isEmpty(),
            )
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun cancelConnectionRacingWithBackgroundPauseAndForegroundResumeCompletesWithoutUncaughtExceptions() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val handler = CoroutineExceptionHandler { _, throwable ->
            val _ = uncaught.add(throwable)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
        val sim = FakeSim("TeardownRacePauseSim")
        try {
            val session = ViewerSession(
                http = noHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                backgroundPauseDelayMs = 1L,
            )
            repeat(5) { round ->
                session.setForeground(true)
                session.connect(loginResult(sim = sim), grid = Grid.AGNI)
                val _ = session.state.awaitState(what = "CONNECTED (round $round)") { it == ConnectionState.CONNECTED }

                val toggled = CompletableDeferred<Unit>()
                val toggleJob = launch(Dispatchers.Default) {
                    var inForeground = false
                    while (isActive) {
                        session.setForeground(inForeground)
                        val _ = toggled.complete(Unit)
                        inForeground = !inForeground
                        delay(1L)
                    }
                }
                try {
                    withTimeout(3_000L) { toggled.await() }
                    delay(5L)
                    session.cancelConnection()
                    val _ = session.state.awaitState(what = "DISCONNECTED (round $round)") {
                        it == ConnectionState.DISCONNECTED
                    }
                } finally {
                    toggleJob.cancelAndJoin()
                }

                assertNull(session.selfId)
                assertNull(getPrivateField<UUID?>(session, "agentIdBacking"))
                assertNull(getPrivateField<UUID?>(session, "sessionIdBacking"))
            }
            assertTrue(
                "Expected no uncaught coroutine exceptions during pause/resume/teardown race, got: ${uncaught.joinToString { it.stackTraceToString() }}",
                uncaught.isEmpty(),
            )
        } finally {
            sim.close()
            scope.cancel()
        }
    }

    @Test
    fun reconnectSnapshotActiveTracksTransientTeardownReconnectConsumptionAndClear() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = FakeSim("ReconnectSnapshotActiveSim")
        try {
            val session = ViewerSession(
                http = noHttp,
                scope = scope,
                endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            )
            val agentId = UUID.randomUUID()
            assertFalse(session.reconnectSnapshotActive.value)

            session.connect(loginResult(sim = sim, agentId = agentId), grid = Grid.AGNI)
            val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }
            assertFalse(session.reconnectSnapshotActive.value)

            // Transient disconnect preserves snapshot and sets reconnectSnapshotActive before clearing parcel.
            getPrivateField<MutableStateFlow<ParcelInfo?>>(session, "_parcel").value = sampleParcel(agentId)
            session.triggerTransientDisconnectForTesting()
            assertEquals(ConnectionState.DISCONNECTED, session.state.value)
            assertNull(session.parcel.value)
            assertTrue(
                "reconnectSnapshotActive must be true after transient teardown",
                session.reconnectSnapshotActive.value,
            )

            // Reconnecting with the same agent and grid consumes the snapshot and flips reconnectSnapshotActive false.
            session.connect(loginResult(sim = sim, agentId = agentId), grid = Grid.AGNI)
            val _ = session.state.awaitState(what = "reconnected CONNECTED") { it == ConnectionState.CONNECTED }
            assertFalse(
                "reconnectSnapshotActive must flip false once connect() consumes the matching snapshot",
                session.reconnectSnapshotActive.value,
            )

            // Another transient disconnect followed by clearReconnectSnapshot() clears reconnectSnapshotActive immediately.
            session.triggerTransientDisconnectForTesting()
            assertTrue(session.reconnectSnapshotActive.value)
            session.clearReconnectSnapshot()
            assertFalse(
                "clearReconnectSnapshot must flip reconnectSnapshotActive false",
                session.reconnectSnapshotActive.value,
            )
        } finally {
            sim.close()
            scope.cancel()
        }
    }
}
