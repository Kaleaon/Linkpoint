package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.MediaVersion
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.scene.ObjectMedia
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class ObjectMediaTest {
    private val updateId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val version1 = "x-mv:0000000001/$updateId"
    private val version2 = "x-mv:0000000002/$updateId"
    private val version0 = "x-mv:0000000000/00000000-0000-0000-0000-000000000000"

    @Test fun parseMediaVersionReadsVersionAndUpdateId() {
        val v = ObjectMedia.parseMediaVersion(version1)
        assertEquals(MediaVersion(1, updateId), v)
        assertEquals(MediaVersion(0, UUID(0, 0)), ObjectMedia.parseMediaVersion(version0))
    }

    @Test fun parseMediaVersionRejectsGarbage() {
        assertNull(ObjectMedia.parseMediaVersion(null))
        assertNull(ObjectMedia.parseMediaVersion(""))
        assertNull(ObjectMedia.parseMediaVersion("https://example.com/video.mp4"))
        assertNull(ObjectMedia.parseMediaVersion("x-mv:0000000001"))
        assertNull(ObjectMedia.parseMediaVersion("x-mv:abc/$updateId"))
        assertNull(ObjectMedia.parseMediaVersion("x-mv:0000000001/not-a-uuid"))
        assertNull(ObjectMedia.parseMediaVersion("x-mv:/$updateId"))
    }

    @Test fun isNewerVersionIsStrictlyGreater() {
        val v1 = MediaVersion(1, updateId)
        val v2 = MediaVersion(2, updateId)
        assertTrue(ObjectMedia.isNewerVersion(v1, null))
        assertTrue(ObjectMedia.isNewerVersion(v2, v1))
        assertFalse(ObjectMedia.isNewerVersion(v1, v1)) // equal is a re-delivery, not an update
        assertFalse(ObjectMedia.isNewerVersion(v1, v2))
        assertFalse(ObjectMedia.isNewerVersion(null, null))
        assertFalse(ObjectMedia.isNewerVersion(null, v1))
    }

    @Test fun parseEntryReadsAllFieldsWithDefaults() {
        val entry = ObjectMedia.parseEntry(
            mapOf(
                "home_url" to "https://example.com/home",
                "current_url" to "https://example.com/now",
                "auto_loop" to true, "auto_play" to true, "auto_scale" to false, "auto_zoom" to true,
                "controls" to 1, "width_pixels" to 1024, "height_pixels" to 512,
                "alt_image_enable" to true, "first_click_interact" to true,
                "whitelist_enable" to true, "whitelist" to listOf("https://example.com/"),
                "perms_interact" to 2, "perms_control" to 1,
            ),
        )
        assertEquals(
            MediaEntry(
                homeUrl = "https://example.com/home", currentUrl = "https://example.com/now",
                autoLoop = true, autoPlay = true, autoScale = false, autoZoom = true,
                controls = 1, widthPx = 1024, heightPx = 512,
                altImageEnable = true, firstClickInteract = true,
                whitelistEnable = true, whitelist = listOf("https://example.com/"),
                permsInteract = 2, permsControl = 1,
            ),
            entry,
        )
        // Missing keys are the viewer's defaults (no media type key exists at all).
        assertEquals(MediaEntry(), ObjectMedia.parseEntry(emptyMap()))
        assertEquals(MediaEntry(), ObjectMedia.parseEntry(mapOf("media_type" to "text/html")))
    }

    @Test fun parseResponseKeepsFaceOrderWithNulls() {
        val (entries, version) = ObjectMedia.parseResponse(
            mapOf(
                "object_media_data" to listOf(
                    mapOf("home_url" to "https://example.com/a", "auto_loop" to true),
                    null,
                    mapOf("home_url" to "https://example.com/c", "width_pixels" to 256),
                    "not-a-map",
                ),
                "media_version" to version2,
            ),
        )
        assertEquals(4, entries.size)
        assertEquals("https://example.com/a", entries[0]?.homeUrl)
        assertTrue(entries[0]?.autoLoop == true)
        assertNull(entries[1])
        assertEquals("https://example.com/c", entries[2]?.homeUrl)
        assertEquals(256, entries[2]?.widthPx)
        assertNull(entries[3])
        assertEquals(MediaVersion(2, updateId), version)
    }

    @Test fun parseResponseWithNoDataIsEmpty() {
        val (entries, version) = ObjectMedia.parseResponse(mapOf("media_version" to version1))
        assertTrue(entries.isEmpty())
        assertEquals(MediaVersion(1, updateId), version)
        val (e2, v2) = ObjectMedia.parseResponse(emptyMap())
        assertTrue(e2.isEmpty())
        assertNull(v2)
    }

    @Test fun mediaTextureIdsAreStableAcrossRefetch() {
        val entries = listOf(MediaEntry(homeUrl = "https://example.com/a"), null, MediaEntry(homeUrl = "https://example.com/c"))
        val first = ObjectMedia.mediaTextureIdsFor(entries, emptyList())
        assertEquals(3, first.size)
        assertTrue(first[0] != ObjectMedia.NULL_ID)
        assertEquals(ObjectMedia.NULL_ID, first[1])
        assertTrue(first[2] != ObjectMedia.NULL_ID)
        assertNotEquals(first[0], first[2])
        // Re-fetch with the same entries keeps the ids — no texture churn.
        assertEquals(first, ObjectMedia.mediaTextureIdsFor(entries, first))
        // A face losing media drops to the null id; a face gaining media gets a fresh one.
        val second = ObjectMedia.mediaTextureIdsFor(listOf(null, MediaEntry(homeUrl = "https://example.com/b"), MediaEntry(homeUrl = "https://example.com/c")), first)
        assertEquals(ObjectMedia.NULL_ID, second[0])
        assertTrue(second[1] != ObjectMedia.NULL_ID)
        assertEquals(first[2], second[2])
    }

    @Test fun requestPayloadRoundTripsThroughLlsdXml() {
        val xml = Llsd.toXml(ObjectMedia.requestPayload(UUID(1, 2), version1))
        val parsed = Llsd.parseXml(xml) as Map<*, *>
        assertEquals(UUID(1, 2), parsed["object_id"])
        assertEquals(version1, parsed["media_version"])
    }

    private fun spec(mediaVersion: String = version1) = ObjectSpec(
        77,
        fullId = UUID(5, 77),
        position = Vec3(10f, 20f, 30f),
        mediaVersion = mediaVersion,
    )

    private fun fullObj(spec: ObjectSpec) = (ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec)).single() as ObjectChange.Full).obj

    @Test fun fullAndCompressedUpdatesCarryTheMediaVersion() {
        val s = spec()
        assertEquals(version1, fullObj(s).mediaVersion)
        val compressed = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, ObjectPackets.compressed(s)).single() as ObjectChange.Full).obj
        assertEquals(version1, compressed.mediaVersion)
        // No media URL at all is null, not an empty string.
        assertNull(fullObj(spec("")).mediaVersion)
    }

    @Test fun applyObjectMediaPopulatesTheFaceList() {
        val store = SceneStore()
        store.process(objectUpdatePacket(spec()))
        val obj = store.get(77)!!
        assertEquals(version1, obj.mediaVersion)
        assertTrue(obj.mediaTextureIds.isEmpty())
        store.applyObjectMedia(obj.fullId!!, listOf(MediaEntry(homeUrl = "https://example.com/a"), null), version1)
        val applied = store.get(77)!!
        assertEquals(2, applied.mediaTextureIds.size)
        assertTrue(applied.mediaTextureIds[0] != ObjectMedia.NULL_ID)
        assertEquals(ObjectMedia.NULL_ID, applied.mediaTextureIds[1])
        assertEquals(version1, applied.mediaVersion)
        // A re-apply of the same entries keeps the ids stable.
        store.applyObjectMedia(obj.fullId, listOf(MediaEntry(homeUrl = "https://example.com/a"), null), version1)
        assertEquals(applied.mediaTextureIds, store.get(77)!!.mediaTextureIds)
    }

    @Test fun pendingMediaAppliesWhenTheObjectArrives() {
        val store = SceneStore()
        val fullId = UUID(5, 77)
        // The cap response arrives before the object is known: it is cached.
        store.applyObjectMedia(fullId, listOf(MediaEntry(homeUrl = "https://example.com/a")), version1)
        assertNull(store.get(77))
        // The Full update carries the same version: the pending media lands.
        store.process(objectUpdatePacket(spec()))
        val obj = store.get(77)!!
        assertEquals(1, obj.mediaTextureIds.size)
        assertTrue(obj.mediaTextureIds[0] != ObjectMedia.NULL_ID)
    }

    @Test fun pendingMediaIsDroppedOnVersionMismatch() {
        val store = SceneStore()
        val fullId = UUID(5, 77)
        store.applyObjectMedia(fullId, listOf(MediaEntry(homeUrl = "https://example.com/a")), version1)
        // The object arrives with a NEWER version: the stale pending entry is dropped, not applied.
        store.process(objectUpdatePacket(spec(version2)))
        val obj = store.get(77)!!
        assertTrue(obj.mediaTextureIds.isEmpty())
        assertEquals(version2, obj.mediaVersion)
    }

    @Test fun pendingMediaIsDroppedWhenTheObjectHasNoMediaVersion() {
        val store = SceneStore()
        store.applyObjectMedia(UUID(5, 77), listOf(MediaEntry(homeUrl = "https://example.com/a")), version1)
        store.process(objectUpdatePacket(spec("")))
        assertTrue(store.get(77)!!.mediaTextureIds.isEmpty())
    }

    @Test fun dirtyMediaTracksFullUpdatesOnlyAndSkipsTerseMotionAndCached() {
        val store = SceneStore()
        // Initial Full update with mediaVersion marks object dirty.
        store.process(objectUpdatePacket(spec(version1)))
        val firstDrain = store.drainDirtyMediaObjects()
        assertEquals(listOf(77L), firstDrain.map { it.localId })
        assertTrue(store.drainDirtyMediaObjects().isEmpty())

        // Re-delivering identical mediaVersion does not re-dirty.
        store.process(objectUpdatePacket(spec(version1)))
        assertTrue(store.drainDirtyMediaObjects().isEmpty())

        // Terse motion packets never mark media dirty.
        val terse = app.linkpoint.core.net.Received(
            Msg.ImprovedTerseObjectUpdate,
            ObjectPackets.terse(77L, Vec3(12f, 22f, 30f)),
        )
        store.process(terse)
        assertTrue(store.drainDirtyMediaObjects().isEmpty())

        // Updating mediaVersion to a newer string marks dirty again.
        store.process(objectUpdatePacket(spec(version2)))
        assertEquals(listOf(77L), store.drainDirtyMediaObjects().map { it.localId })
    }

    @Test fun markAllMediaDirtyCatchesUpEarlyObjectsAndRequeueSupportsCapRollover() {
        val store = SceneStore()
        store.process(objectUpdatePacket(ObjectSpec(10, fullId = UUID(1, 10), position = Vec3.ZERO, mediaVersion = version1)))
        store.process(objectUpdatePacket(ObjectSpec(11, fullId = UUID(1, 11), position = Vec3.ZERO, mediaVersion = "")))
        store.process(objectUpdatePacket(ObjectSpec(12, fullId = UUID(1, 12), position = Vec3.ZERO, mediaVersion = version2)))
        // Drain before capability arrival (simulates ObjectUpdate arriving before ObjectMedia cap).
        assertEquals(setOf(10L, 12L), store.drainDirtyMediaObjects().map { it.localId }.toSet())
        assertTrue(store.drainDirtyMediaObjects().isEmpty())

        // Capability arrives: markAllMediaDirty re-queues only objects carrying a mediaVersion.
        store.markAllMediaDirty()
        val caughtUp = store.drainDirtyMediaObjects().map { it.localId }.toSet()
        assertEquals(setOf(10L, 12L), caughtUp)

        // Simulate batch cap rollover: requeue one id and verify next drain receives it.
        store.requeueDirtyMedia(12L)
        assertEquals(listOf(12L), store.drainDirtyMediaObjects().map { it.localId })
    }

    @Test fun killObjectRemovesDirtyMediaAndEmitsKilledFullId() {
        val store = SceneStore()
        val id = UUID(5, 77)
        store.process(objectUpdatePacket(ObjectSpec(77, fullId = id, position = Vec3.ZERO, mediaVersion = version1)))
        // Kill before draining media dirty set.
        store.process(app.linkpoint.core.net.Received(Msg.KillObject, ObjectPackets.kill(listOf(77L))))
        assertTrue(store.drainDirtyMediaObjects().isEmpty())
        assertEquals(setOf(id), store.drainKilledFullIds())
        assertTrue(store.drainKilledFullIds().isEmpty())
    }

    @Test fun serializeEntryAndUpdatePayloadRoundTripAllFifteenFields() {
        val objectId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val fullEntry = MediaEntry(
            homeUrl = "https://shop.example.org/catalog",
            currentUrl = "https://shop.example.org/catalog?page=2",
            autoLoop = true,
            autoPlay = true,
            autoScale = true,
            autoZoom = true,
            controls = ObjectMedia.CONTROLS_MINI,
            widthPx = 1280,
            heightPx = 720,
            altImageEnable = true,
            firstClickInteract = true,
            whitelistEnable = true,
            whitelist = listOf("https://shop.example.org/*", "https://cdn.example.org/*"),
            permsInteract = ObjectMediaPlayback.PERM_OWNER or ObjectMediaPlayback.PERM_GROUP,
            permsControl = ObjectMediaPlayback.PERM_OWNER,
        )
        val serializedMap = ObjectMedia.serializeEntry(fullEntry)
        assertEquals(15, serializedMap.size)
        assertEquals(fullEntry, ObjectMedia.parseEntry(serializedMap))

        val payload = ObjectMedia.updatePayload(objectId, listOf(fullEntry, null, MediaEntry(homeUrl = "https://example.org/f2")))
        val xml = Llsd.toXml(payload)
        val parsed = Llsd.parseXml(xml).asLlsdMap()
        assertNotNull(parsed)
        assertEquals("UPDATE", parsed!!["verb"])
        assertEquals(objectId, parsed["object_id"])
        val rawData = parsed["object_media_data"].asLlsdList()
        assertNotNull(rawData)
        assertEquals(3, rawData!!.size)
        assertNull(rawData[1])

        val (roundTripped, _) = ObjectMedia.parseResponse(parsed)
        assertEquals(3, roundTripped.size)
        assertEquals(fullEntry, roundTripped[0])
        assertNull(roundTripped[1])
        assertEquals(MediaEntry(homeUrl = "https://example.org/f2"), roundTripped[2])
    }

    @Test fun viewerSessionUpdateObjectMediaSetsHasMediaPostsUpdatePreservesUntouchedFacesAndRemovesMedia() = runBlocking {
        val objId = UUID.randomUUID()
        val localId = 5L
        val mediaCapUrl = "http://127.0.0.1:9199/cap/ObjectMedia"
        val seedCapUrl = "http://127.0.0.1:9199/cap/seed"
        val postedPayloads = CopyOnWriteArrayList<Map<String, Any?>>()
        var versionCounter = 1
        var latestMediaData: Any? = null
        val fakeHttp = FakeHttp { url, body ->
            when (url) {
                seedCapUrl -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("ObjectMedia" to mediaCapUrl)).toByteArray(Charsets.UTF_8),
                )

                mediaCapUrl -> {
                    val reqMap = Llsd.parseXml(body).asLlsdMap().orEmpty()
                    if (reqMap["verb"] == "UPDATE") {
                        val _ = postedPayloads.add(reqMap)
                        latestMediaData = reqMap["object_media_data"]
                        val nextVersion = "x-mv:${(++versionCounter).toString().padStart(10, '0')}/$updateId"
                        HttpResponse(
                            200,
                            Llsd.toXml(
                                mapOf(
                                    "object_media_data" to latestMediaData,
                                    "media_version" to nextVersion,
                                ),
                            ).toByteArray(Charsets.UTF_8),
                        )
                    } else {
                        HttpResponse(404, ByteArray(0))
                    }
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(fakeHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, seedCap = seedCapUrl))
                val _ = session.scene.awaitObject(localId)
                val existingFace1 = MediaEntry(
                    homeUrl = "https://existing.example.org/face1",
                    currentUrl = "https://existing.example.org/face1",
                    widthPx = 512,
                    heightPx = 512,
                )
                session.scene.updateObjectLocal(localId) {
                    it.copy(fullId = objId)
                }
                session.scene.applyObjectMedia(objId, listOf(null, existingFace1), version1)

                session.capabilities.awaitStateValue(what = "ObjectMedia capability") { caps ->
                    caps["ObjectMedia"]
                }

                val newFace0 = MediaEntry(
                    homeUrl = "https://shop.example.org/catalog",
                    currentUrl = "https://shop.example.org/catalog",
                    autoPlay = true,
                    autoScale = true,
                    widthPx = 1024,
                    heightPx = 512,
                    firstClickInteract = true,
                    permsInteract = ObjectMediaPlayback.PERM_OWNER,
                    permsControl = ObjectMediaPlayback.PERM_OWNER,
                )
                val applyResult = session.updateObjectMedia(localId, listOf(0), newFace0)
                assertTrue(applyResult.isSuccess)
                assertEquals(1, postedPayloads.size)
                assertEquals("UPDATE", postedPayloads[0]["verb"])
                assertEquals(objId, postedPayloads[0]["object_id"])

                val updatedObj = session.scene.get(localId)!!
                assertTrue(updatedObj.textures!!.face(0).hasMedia)
                assertFalse(updatedObj.textures.face(1).hasMedia)
                assertEquals(newFace0, updatedObj.mediaEntries[0])
                assertEquals(existingFace1, updatedObj.mediaEntries[1])
                assertNotNull(session.mediaImplFor(objId, 0))

                // Out-of-range pixel size (> 2048) is rejected before sending
                val invalidSizeResult = session.updateObjectMedia(
                    localId,
                    listOf(0),
                    newFace0.copy(widthPx = ObjectMediaPlayback.MAX_TEXTURE_SIZE + 1),
                )
                assertTrue(invalidSizeResult.isFailure)
                assertEquals(1, postedPayloads.size)

                // Remove media from face 0 while preserving face 1
                val removeResult = session.updateObjectMedia(localId, listOf(0), null)
                assertTrue(removeResult.isSuccess)
                assertEquals(2, postedPayloads.size)
                val removeRawData = postedPayloads[1]["object_media_data"].asLlsdList()!!
                assertNull(removeRawData[0])
                assertNotNull(removeRawData[1])

                val afterRemove = session.scene.get(localId)!!
                assertFalse(afterRemove.textures!!.face(0).hasMedia)
                assertNull(afterRemove.mediaEntries[0])
                assertEquals(existingFace1, afterRemove.mediaEntries[1])
                assertNull(session.mediaImplFor(objId, 0))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test fun viewerSessionUpdateObjectMediaRejectsMissingCapAndOutOfRangeSize() = runBlocking {
        val objId = UUID.randomUUID()
        val localId = 5L
        val fakeHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
        FakeSim().use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = createTestViewerSession(fakeHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(loginResult(sim, seedCap = ""))
                val _ = session.scene.awaitObject(localId)
                session.scene.updateObjectLocal(localId) { it.copy(fullId = objId) }

                val missingCapResult = session.updateObjectMedia(
                    localId,
                    listOf(0),
                    MediaEntry(homeUrl = "https://example.org", widthPx = 1024, heightPx = 512),
                )
                assertTrue(missingCapResult.isFailure)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    private fun loginResult(sim: FakeSim, seedCap: String = "") = app.linkpoint.core.login.LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = seedCap,
        firstName = "Builder",
        lastName = "One",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun objectUpdatePacket(spec: ObjectSpec) = app.linkpoint.core.net.Received(Msg.ObjectUpdate, ObjectPackets.full(spec))
}
