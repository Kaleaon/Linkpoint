package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ParcelCategory
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.voice.VoiceModeration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelFlagsAndCapabilityUpdateTest {
    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    @Test
    fun parcelFlagsMatchCanonicalLlParcelFlagsBitPositions() {
        assertEquals(0x00000001L, ParcelFlags.ALLOW_FLY)
        assertEquals(0x00000002L, ParcelFlags.ALLOW_OTHER_SCRIPTS)
        assertEquals(0x00000008L, ParcelFlags.FOR_SALE)
        assertEquals(0x00000010L, ParcelFlags.ALLOW_LANDMARK)
        assertEquals(0x00000020L, ParcelFlags.ALLOW_TERRAFORM)
        assertEquals(0x00000040L, ParcelFlags.ALLOW_DAMAGE)
        assertEquals(0x00000080L, ParcelFlags.CREATE_OBJECTS)
        assertEquals(0x00000100L, ParcelFlags.USE_ACCESS_GROUP)
        assertEquals(0x00000200L, ParcelFlags.USE_ACCESS_LIST)
        assertEquals(0x00000400L, ParcelFlags.USE_BAN_LIST)
        assertEquals(0x00000800L, ParcelFlags.USE_PASS_LIST)
        assertEquals(0x00001000L, ParcelFlags.SHOW_DIRECTORY)
        assertEquals(0x00002000L, ParcelFlags.ALLOW_DEED_TO_GROUP)
        assertEquals(0x00008000L, ParcelFlags.SOUND_LOCAL)
        assertEquals(0x00200000L, ParcelFlags.RESTRICT_PUSHOBJECT)
        assertEquals(0x00400000L, ParcelFlags.DENY_ANONYMOUS)
        assertEquals(0x02000000L, ParcelFlags.ALLOW_GROUP_SCRIPTS)
        assertEquals(0x04000000L, ParcelFlags.CREATE_GROUP_OBJECTS)
        assertEquals(0x08000000L, ParcelFlags.ALLOW_ALL_OBJECT_ENTRY)
        assertEquals(0x10000000L, ParcelFlags.ALLOW_GROUP_OBJECT_ENTRY)
        assertEquals(0x20000000L, ParcelFlags.ALLOW_VOICE_CHAT)
        assertEquals(0x40000000L, ParcelFlags.USE_ESTATE_VOICE_CHAN)
        assertEquals(0x80000000L, ParcelFlags.DENY_AGEUNVERIFIED)
        assertTrue("Bit 31 must remain unsigned positive Long", ParcelFlags.DENY_AGEUNVERIFIED > 0L)
    }

    @Test
    fun voiceModerationDecodesCanonicalVoiceFlagsIdenticallyToModels() {
        assertEquals(ParcelFlags.ALLOW_VOICE_CHAT, VoiceModeration.PARCEL_FLAG_ALLOW_VOICE_CHAT.toLong() and 0xFFFFFFFFL)
        assertEquals(
            ParcelFlags.USE_ESTATE_VOICE_CHAN,
            VoiceModeration.PARCEL_FLAG_USE_ESTATE_VOICE_CHAN.toLong() and 0xFFFFFFFFL,
        )

        val restrictedWithAgeGate = (
            ParcelFlags.ALLOW_VOICE_CHAT or
                ParcelFlags.DENY_AGEUNVERIFIED
            ).toInt()
        val restrictedView = VoiceModeration.ParcelView.fromFlags(
            localId = 7,
            parcelFlags = restrictedWithAgeGate,
            ownerId = selfId,
            groupId = null,
            isGroupOwned = false,
        )
        assertNotNull(restrictedView)
        assertTrue(restrictedView!!.allowsVoice)
        assertTrue(restrictedView.voiceRestricted)

        val estateVoiceWithAgeGate = (
            ParcelFlags.ALLOW_VOICE_CHAT or
                ParcelFlags.USE_ESTATE_VOICE_CHAN or
                ParcelFlags.DENY_AGEUNVERIFIED
            ).toInt()
        val estateView = VoiceModeration.ParcelView.fromFlags(
            localId = 8,
            parcelFlags = estateVoiceWithAgeGate,
            ownerId = selfId,
            groupId = null,
            isGroupOwned = false,
        )
        assertNotNull(estateView)
        assertTrue(estateView!!.allowsVoice)
        assertFalse(estateView.voiceRestricted)
    }

    @Test
    fun capsWantedRequestsParcelPropertiesUpdate() {
        assertTrue(Caps.WANTED.contains("ParcelPropertiesUpdate"))
    }

    @Test
    fun updateParcelPropertiesPostsToCapabilityWhenGrantedAndParsesObscureMediaData() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            val initialFlags = ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_VOICE_CHAT or ParcelFlags.DENY_AGEUNVERIFIED
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 42,
                                "Name" to "Sunset Jazz Club",
                                "Desc" to "Live music venue",
                                "Area" to 4096,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to initialFlags.toInt(),
                                "SalePrice" to 0,
                                "MusicURL" to "https://stream.sunsetjazz.example/live",
                                "MediaURL" to "https://sunsetjazz.example/stage",
                            ),
                        ),
                        "MediaData" to listOf(
                            mapOf(
                                "ObscureMusic" to 1,
                                "ObscureMedia" to 0,
                            ),
                        ),
                    ),
                ),
            )
            val postedCapBody = CompletableDeferred<ByteArray>()
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://cap.test/eq",
                                "ParcelPropertiesUpdate" to "http://cap.test/parcel-update",
                            ),
                        ).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    "http://cap.test/parcel-update" -> {
                        val _ = postedCapBody.complete(body)
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 102,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "http://cap.test/seed",
                        firstName = "Club",
                        lastName = "Host",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )

                val loaded = session.parcel.awaitStateValue(what = "parcel 42") { it?.takeIf { p -> p.localId == 42 } }
                assertEquals(initialFlags, loaded.parcelFlags)
                assertTrue(loaded.obscureMusic)
                assertFalse(loaded.obscureMedia)

                val updatedFlags =
                    ParcelFlags.ALLOW_FLY or
                        ParcelFlags.ALLOW_VOICE_CHAT or
                        ParcelFlags.SOUND_LOCAL or
                        ParcelFlags.DENY_ANONYMOUS or
                        ParcelFlags.DENY_AGEUNVERIFIED
                val updateFlags =
                    ParcelUpdateFlags.MUSIC_URL or ParcelUpdateFlags.MEDIA_URL or ParcelUpdateFlags.PARCEL_FLAGS

                assertTrue(
                    session.updateParcelProperties(
                        name = loaded.name,
                        description = loaded.description,
                        musicUrl = "https://stream.sunsetjazz.example/vip",
                        mediaUrl = "https://sunsetjazz.example/vip-stage",
                        parcelFlags = updatedFlags,
                        updateFlags = updateFlags,
                        obscureMusic = true,
                        obscureMedia = true,
                    ),
                )

                val body = withTimeout(5_000L) { postedCapBody.await() }
                val map = Llsd.parseXml(body).asLlsdMap()
                assertNotNull(map)
                assertEquals(42, map!!["local_id"])
                assertEquals(true, map["obscure_music"])
                assertEquals(true, map["obscure_media"])
                assertEquals("https://stream.sunsetjazz.example/vip", map["music_url"])
                assertEquals("https://sunsetjazz.example/vip-stage", map["media_url"])
                assertEquals(updatedFlags, decodeBigEndianU32(map["parcel_flags"] as ByteArray))
                assertEquals(updateFlags, decodeBigEndianU32(map["flags"] as ByteArray))

                delay(80)
                assertFalse("UDP fallback must not fire when HTTP cap succeeds", sim.received.contains(Msg.ParcelPropertiesUpdate))
            } finally {
                session.logout()
                eqQueue.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun updateParcelPropertiesFallsBackToUdpWhenCapabilityIsAbsent() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 55,
                                "Name" to "Legacy OpenSim Lot",
                                "Desc" to "No HTTP parcel update cap",
                                "Area" to 512,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to ParcelFlags.ALLOW_FLY.toInt(),
                                "SalePrice" to 0,
                                "MusicURL" to "https://stream.example/old",
                                "MediaURL" to "https://media.example/old",
                            ),
                        ),
                    ),
                ),
            )
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://cap.test/eq")).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 103,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "http://cap.test/seed",
                        firstName = "Open",
                        lastName = "Sim",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )

                val loaded = session.parcel.awaitStateValue(what = "parcel 55") { it?.takeIf { p -> p.localId == 55 } }
                val updatedFlags = ParcelFlags.ALLOW_FLY or ParcelFlags.SOUND_LOCAL or ParcelFlags.DENY_AGEUNVERIFIED
                assertTrue(
                    session.updateParcelProperties(
                        name = loaded.name,
                        description = loaded.description,
                        musicUrl = "https://stream.example/new",
                        mediaUrl = "https://media.example/new",
                        parcelFlags = updatedFlags,
                        updateFlags = ParcelUpdateFlags.MUSIC_URL or ParcelUpdateFlags.MEDIA_URL or ParcelUpdateFlags.PARCEL_FLAGS,
                        obscureMusic = true,
                        obscureMedia = true,
                    ),
                )

                val udpBody = sim.awaitPacket(Msg.ParcelPropertiesUpdate)
                val r = WireReader(udpBody)
                assertEquals(sim.agent, r.uuid())
                r.uuid() // sessionId
                assertEquals(55, r.s32())
                assertEquals(
                    ParcelUpdateFlags.MUSIC_URL or ParcelUpdateFlags.MEDIA_URL or ParcelUpdateFlags.PARCEL_FLAGS,
                    r.u32(),
                )
                assertEquals(updatedFlags, r.u32())
                assertEquals(0, r.s32()) // salePrice
                assertEquals("Legacy OpenSim Lot", r.str1())
                assertEquals("No HTTP parcel update cap", r.str1())
                assertEquals("https://stream.example/new", r.str1())
                assertEquals("https://media.example/new", r.str1())
            } finally {
                session.logout()
                eqQueue.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun parcelCategoryFromCodeMapsOfficialCodesAndFallsBackToNone() {
        assertEquals(ParcelCategory.NONE, ParcelCategory.fromCode(0))
        assertEquals(ParcelCategory.LINDEN, ParcelCategory.fromCode(1))
        assertEquals(ParcelCategory.ARTS, ParcelCategory.fromCode(3))
        assertEquals(ParcelCategory.HANGOUT, ParcelCategory.fromCode(7))
        assertEquals(ParcelCategory.SHOPPING, ParcelCategory.fromCode(11))
        assertEquals(ParcelCategory.OTHER, ParcelCategory.fromCode(13))
        assertEquals(ParcelCategory.RENTAL, ParcelCategory.fromCode(14))
        assertEquals(ParcelCategory.NONE, ParcelCategory.fromCode(-1))
        assertEquals(ParcelCategory.NONE, ParcelCategory.fromCode(99))
    }

    @Test
    fun parsesCategoryAndSnapshotIdAndPreservesMetadataOnUnrelatedAndFullCapSaves() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            val initialSnapshotId = UUID.fromString("22222222-2222-2222-2222-222222222222")
            val initialMediaId = UUID.fromString("33333333-3333-3333-3333-333333333333")
            val nextSnapshotId = UUID.fromString("44444444-4444-4444-4444-444444444444")
            val nextMediaId = UUID.fromString("55555555-5555-5555-5555-555555555555")
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 77,
                                "Name" to "Cinema Plaza",
                                "Desc" to "Outdoor theater",
                                "Area" to 4096,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to (ParcelFlags.ALLOW_FLY or ParcelFlags.SHOW_DIRECTORY).toInt(),
                                "SalePrice" to 0,
                                "MusicURL" to "https://stream.cinema.example/lofi",
                                "MediaURL" to "https://media.cinema.example/screen.mp4",
                                "MediaID" to initialMediaId,
                                "MediaAutoScale" to 1,
                                "Category" to ParcelCategory.ARTS.code,
                                "SnapshotID" to initialSnapshotId,
                            ),
                        ),
                        "MediaData" to listOf(
                            mapOf(
                                "MediaType" to "video/mp4",
                                "MediaDesc" to "Main stage video",
                                "MediaWidth" to 1024,
                                "MediaHeight" to 512,
                                "MediaLoop" to 1,
                            ),
                        ),
                    ),
                ),
            )
            val postedBodies = mutableListOf<CompletableDeferred<ByteArray>>(
                CompletableDeferred(),
                CompletableDeferred(),
            )
            var postIdx = 0
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "EventQueueGet" to "http://cap.test/eq",
                                "ParcelPropertiesUpdate" to "http://cap.test/parcel-update",
                            ),
                        ).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    "http://cap.test/parcel-update" -> {
                        val idx = postIdx++
                        if (idx < postedBodies.size) {
                            val _ = postedBodies[idx].complete(body)
                        }
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                    }

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 104,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "http://cap.test/seed",
                        firstName = "Cinema",
                        lastName = "Owner",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )

                val loaded = session.parcel.awaitStateValue(what = "parcel 77") { it?.takeIf { p -> p.localId == 77 } }
                assertEquals(ParcelCategory.ARTS.code, loaded.category)
                assertEquals(initialSnapshotId, loaded.snapshotId)
                assertEquals(initialMediaId, loaded.media?.mediaId)
                assertEquals("video/mp4", loaded.media?.type)
                assertEquals("Main stage video", loaded.media?.description)
                assertEquals(1024, loaded.media?.width)
                assertEquals(512, loaded.media?.height)
                assertEquals(true, loaded.media?.loop)
                assertEquals(true, loaded.media?.autoScale)

                // Unrelated save must preserve category, snapshotId, and media metadata without clobbering.
                assertTrue(
                    session.updateParcelProperties(
                        name = "Cinema Plaza Renovated",
                        description = loaded.description,
                        musicUrl = loaded.musicUrl,
                        mediaUrl = loaded.mediaUrl,
                        parcelFlags = loaded.parcelFlags,
                        updateFlags = ParcelUpdateFlags.GENERAL,
                    ),
                )
                val preservedMap = Llsd.parseXml(withTimeout(5_000L) { postedBodies[0].await() }).asLlsdMap()!!
                assertEquals(ParcelCategory.ARTS.code, preservedMap["category"])
                assertEquals(initialSnapshotId, preservedMap["snapshot_id"])
                assertEquals(initialMediaId, preservedMap["media_id"])
                assertEquals(true, preservedMap["auto_scale"])
                assertFalse(preservedMap.containsKey("media_auto_scale"))
                assertEquals("video/mp4", preservedMap["media_type"])
                assertEquals("Main stage video", preservedMap["media_desc"])
                assertEquals(1024, preservedMap["media_width"])
                assertEquals(512, preservedMap["media_height"])
                assertEquals(true, preservedMap["media_loop"])

                // Explicit edit serializes updated media & search metadata and clamps dimensions to 0..2048.
                assertTrue(
                    session.updateParcelProperties(
                        name = loaded.name,
                        description = loaded.description,
                        musicUrl = loaded.musicUrl,
                        mediaUrl = "https://media.cinema.example/trailer.webm",
                        parcelFlags = loaded.parcelFlags,
                        updateFlags = ParcelUpdateFlags.MEDIA_URL or
                            ParcelUpdateFlags.MEDIA_ID or
                            ParcelUpdateFlags.MEDIA_AUTO_SCALE or
                            ParcelUpdateFlags.CATEGORY or
                            ParcelUpdateFlags.SNAPSHOT_ID,
                        mediaId = nextMediaId,
                        mediaAutoScale = false,
                        mediaType = "video/webm",
                        mediaDescription = "Feature trailer",
                        mediaWidth = 4096,
                        mediaHeight = -10,
                        mediaLoop = false,
                        category = ParcelCategory.STAGE.code,
                        snapshotId = nextSnapshotId,
                    ),
                )
                val editedMap = Llsd.parseXml(withTimeout(5_000L) { postedBodies[1].await() }).asLlsdMap()!!
                assertEquals(ParcelCategory.STAGE.code, editedMap["category"])
                assertEquals(nextSnapshotId, editedMap["snapshot_id"])
                assertEquals(nextMediaId, editedMap["media_id"])
                assertEquals(false, editedMap["auto_scale"])
                assertFalse(editedMap.containsKey("media_auto_scale"))
                assertEquals("video/webm", editedMap["media_type"])
                assertEquals("Feature trailer", editedMap["media_desc"])
                assertEquals(2048, editedMap["media_width"])
                assertEquals(0, editedMap["media_height"])
                assertEquals(false, editedMap["media_loop"])
            } finally {
                session.logout()
                eqQueue.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun parsesZeroSnapshotIdAsNullAndSerializesCategorySnapshotAndMediaOverUdp() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            val targetMediaId = UUID.fromString("66666666-6666-6666-6666-666666666666")
            val targetSnapshotId = UUID.fromString("77777777-7777-7777-7777-777777777777")
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 88,
                                "Name" to "UDP Only Lot",
                                "Desc" to "Legacy sim",
                                "Area" to 512,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to ParcelFlags.ALLOW_FLY.toInt(),
                                "SalePrice" to 0,
                                "MusicURL" to "",
                                "MediaURL" to "",
                                "Category" to ParcelCategory.HANGOUT.code,
                                "SnapshotID" to Messages.NULL_UUID,
                            ),
                        ),
                    ),
                ),
            )
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://cap.test/eq")).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 105,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "http://cap.test/seed",
                        firstName = "Udp",
                        lastName = "Owner",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )

                val loaded = session.parcel.awaitStateValue(what = "parcel 88") { it?.takeIf { p -> p.localId == 88 } }
                assertEquals(ParcelCategory.HANGOUT.code, loaded.category)
                assertNull("Zero SnapshotID must normalize to null", loaded.snapshotId)

                val updateFlags = ParcelUpdateFlags.MEDIA_ID or
                    ParcelUpdateFlags.MEDIA_AUTO_SCALE or
                    ParcelUpdateFlags.CATEGORY or
                    ParcelUpdateFlags.SNAPSHOT_ID
                assertTrue(
                    session.updateParcelProperties(
                        name = loaded.name,
                        description = loaded.description,
                        musicUrl = loaded.musicUrl,
                        mediaUrl = loaded.mediaUrl,
                        parcelFlags = loaded.parcelFlags,
                        updateFlags = updateFlags,
                        mediaId = targetMediaId,
                        mediaAutoScale = false,
                        category = ParcelCategory.SHOPPING.code,
                        snapshotId = targetSnapshotId,
                    ),
                )

                val udpBody = sim.awaitPacket(Msg.ParcelPropertiesUpdate)
                val r = WireReader(udpBody)
                assertEquals(sim.agent, r.uuid())
                r.uuid() // sessionId
                assertEquals(88, r.s32())
                assertEquals(updateFlags, r.u32())
                assertEquals(ParcelFlags.ALLOW_FLY, r.u32())
                assertEquals(0, r.s32()) // salePrice
                assertEquals("UDP Only Lot", r.str1())
                assertEquals("Legacy sim", r.str1())
                assertEquals("", r.str1())
                assertEquals("", r.str1())
                assertEquals(targetMediaId, r.uuid())
                assertEquals(0, r.u8()) // mediaAutoScale = false
                assertEquals(Messages.NULL_UUID, r.uuid()) // groupId
                assertEquals(0, r.s32()) // passPrice
                assertEquals(0f, r.f32(), 0.001f) // passHours
                assertEquals(ParcelCategory.SHOPPING.code, r.u8()) // Category
                assertEquals(Messages.NULL_UUID, r.uuid()) // AuthBuyerID
                assertEquals(targetSnapshotId, r.uuid()) // SnapshotID
            } finally {
                session.logout()
                eqQueue.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun preservesExplicitMediaAutoScaleFalseWhenOtherMediaFieldsAreEmpty() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 89,
                                "Name" to "AutoScale Off Lot",
                                "Desc" to "Explicit false",
                                "Area" to 512,
                                "OwnerID" to sim.agent,
                                "OwnerIsGroup" to false,
                                "ParcelFlags" to ParcelFlags.ALLOW_FLY.toInt(),
                                "SalePrice" to 0,
                                "MusicURL" to "",
                                "MediaURL" to "",
                                "MediaID" to Messages.NULL_UUID,
                                "MediaAutoScale" to 0,
                            ),
                        ),
                    ),
                ),
            )
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://cap.test/eq")).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 106,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "http://cap.test/seed",
                        firstName = "Media",
                        lastName = "Owner",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )

                val loaded = session.parcel.awaitStateValue(what = "parcel 89") { it?.takeIf { p -> p.localId == 89 } }
                assertNotNull("Explicit MediaAutoScale=false must not drop ParcelMedia", loaded.media)
                assertEquals(false, loaded.media?.autoScale)
            } finally {
                session.logout()
                eqQueue.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun parcelPropertiesParsesPerCategoryPrimCountsAndPreservesNullWhenOmitted() = runBlocking {
        FakeSim().use { sim ->
            val eqQueue = ScriptedEventQueue()
            eqQueue.enqueue(
                mapOf(
                    "message" to "ParcelProperties",
                    "body" to mapOf(
                        "ParcelData" to listOf(
                            mapOf(
                                "LocalID" to 77,
                                "Name" to "Gallery Loft",
                                "Desc" to "Sculpture exhibition",
                                "Area" to 2048,
                                "OwnerID" to sim.agent,
                                "MaxPrims" to 703,
                                "TotalPrims" to 215,
                                "OwnerPrims" to 120,
                                "GroupPrims" to 64,
                                "OtherPrims" to 23,
                                "TempPrims" to 8,
                            ),
                        ),
                    ),
                ),
            )
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://cap.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("EventQueueGet" to "http://cap.test/eq")).toByteArray(),
                    )

                    "http://cap.test/eq" -> eqQueue.pollResponse()

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = scope)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 107,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "http://cap.test/seed",
                        firstName = "Prim",
                        lastName = "Tester",
                        regionX = 256000,
                        regionY = 256256,
                        message = "",
                        buddies = emptyList(),
                        inventoryRootId = null,
                        mfaHash = null,
                        raw = emptyMap(),
                    ),
                )

                val first = session.parcel.awaitStateValue(what = "parcel 77") { it?.takeIf { p -> p.localId == 77 } }
                assertEquals(703, first.maxPrims)
                assertEquals(215, first.totalPrims)
                assertEquals(120, first.ownerPrims)
                assertEquals(64, first.groupPrims)
                assertEquals(23, first.otherPrims)
                assertEquals(8, first.tempPrims)

                eqQueue.enqueue(
                    mapOf(
                        "message" to "ParcelProperties",
                        "body" to mapOf(
                            "ParcelData" to listOf(
                                mapOf(
                                    "LocalID" to 78,
                                    "Name" to "Classic Sim Parcel",
                                    "Desc" to "Simulator omits TempPrims",
                                    "Area" to 1024,
                                    "OwnerID" to sim.agent,
                                    "MaxPrims" to 351,
                                    "TotalPrims" to 85,
                                    "OwnerPrims" to 50,
                                    "GroupPrims" to 20,
                                    "OtherPrims" to 15,
                                ),
                            ),
                        ),
                    ),
                )

                val second = session.parcel.awaitStateValue(what = "parcel 78") { it?.takeIf { p -> p.localId == 78 } }
                assertEquals(351, second.maxPrims)
                assertEquals(85, second.totalPrims)
                assertEquals(50, second.ownerPrims)
                assertEquals(20, second.groupPrims)
                assertEquals(15, second.otherPrims)
                assertNull(second.tempPrims)
            } finally {
                session.logout()
                eqQueue.close()
                scope.cancel()
            }
        }
    }

    private fun decodeBigEndianU32(bytes: ByteArray): Long {
        assertEquals(4, bytes.size)
        return ((bytes[0].toLong() and 0xFFL) shl 24) or
            ((bytes[1].toLong() and 0xFFL) shl 16) or
            ((bytes[2].toLong() and 0xFFL) shl 8) or
            (bytes[3].toLong() and 0xFFL)
    }
}
