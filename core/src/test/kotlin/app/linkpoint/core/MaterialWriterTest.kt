package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MAX_MATERIAL_UPDATES
import app.linkpoint.core.scene.MaterialUpdate
import app.linkpoint.core.scene.MaterialWriter
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Outbound ModifyMaterialParams write path (design §6, step 7; pinned official
 * viewer cf58687, llgltfmateriallist.h:88-97 + llgltfmateriallist.cpp:62-125,
 * :325-391, :435-466, :719-757): the request is one LLSD array per POST, each
 * element exactly {object_id, side, gltf_json} or {object_id, side, asset_id};
 * the validator rejects a null object id, a missing payload, or both payload
 * forms; flush POSTs to the cap, parses success/message, and clears the queue
 * with no retry; 255 pending updates is the flush trigger.
 */
class MaterialWriterTest {
    private val objectId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val assetId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val baseUuid = UUID.fromString("22222222-3333-4444-5555-666666666666")
    private val mrUuid = UUID.fromString("33333333-4444-5555-6666-777777777777")
    private val capUrl = "https://example.invalid/cap/modify-material-params"

    private class RecordingHttp(var reply: HttpResponse) : Http {
        val posts = ArrayList<Triple<String, ByteArray, String>>()
        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
        override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
            posts += Triple(url, body, contentType)
            return reply
        }
    }

    private fun successReply() = HttpResponse(200, Llsd.toXml(mapOf("success" to true)).toByteArray())
    private fun writer(http: RecordingHttp, cap: String? = capUrl) = MaterialWriter(http, { cap })

    private fun elementsOf(xml: String): List<Map<String, Any?>> {
        val parsed = Llsd.parseXml(xml.toByteArray())
        val list = parsed.asLlsdList() ?: error("request is not an LLSD array")
        return list.map { it.asLlsdMap() ?: error("element is not an LLSD map") }
    }

    @Test fun modifyBuildsGltfJsonElement() {
        val w = writer(RecordingHttp(successReply()))
        val req = w.buildRequest(listOf(MaterialUpdate.Modify(objectId, 2, """{"materials":[{}]}""")))
        val el = elementsOf(req)
        assertEquals(1, el.size)
        assertEquals(objectId, el[0]["object_id"])
        assertEquals(2, el[0]["side"])
        assertEquals("""{"materials":[{}]}""", el[0]["gltf_json"])
        assertFalse(el[0].containsKey("asset_id"))
        assertEquals(3, el[0].size)
    }

    @Test fun applyBuildsAssetIdElement() {
        val w = writer(RecordingHttp(successReply()))
        val req = w.buildRequest(listOf(MaterialUpdate.Apply(objectId, 0, assetId)))
        val el = elementsOf(req)
        assertEquals(1, el.size)
        assertEquals(objectId, el[0]["object_id"])
        assertEquals(0, el[0]["side"])
        assertEquals(assetId, el[0]["asset_id"])
        assertFalse(el[0].containsKey("gltf_json"))
        assertEquals(3, el[0].size)
    }

    @Test fun mixedRequestNeverPutsBothKeysInOneElement() {
        val w = writer(RecordingHttp(successReply()))
        val req = w.buildRequest(
            listOf(
                MaterialUpdate.Modify(objectId, 0, "{}"),
                MaterialUpdate.Apply(objectId, 1, assetId),
                MaterialUpdate.Apply(objectId, 2, Llsd.NIL_UUID),
            ),
        )
        val el = elementsOf(req)
        assertEquals(3, el.size)
        assertTrue(el[0].containsKey("gltf_json") && !el[0].containsKey("asset_id"))
        assertTrue(el[1].containsKey("asset_id") && !el[1].containsKey("gltf_json"))
        assertEquals(Llsd.NIL_UUID, el[2]["asset_id"])
    }

    @Test fun emptyGltfJsonIsRejected() {
        val w = writer(RecordingHttp(successReply()))
        assertFalse(w.queueModify(objectId, 0, ""))
        assertEquals(0, w.pendingCount)
    }

    @Test fun nullObjectIdIsRejected() {
        val w = writer(RecordingHttp(successReply()))
        assertFalse(w.queueModify(Llsd.NIL_UUID, 0, "{}"))
        assertFalse(w.queueApply(Llsd.NIL_UUID, 0, assetId))
        assertEquals(0, w.pendingCount)
    }

    @Test fun negativeSideIsRejected() {
        val w = writer(RecordingHttp(successReply()))
        assertFalse(w.queueModify(objectId, -1, "{}"))
        assertFalse(w.queueApply(objectId, -1, assetId))
        assertEquals(0, w.pendingCount)
    }

    @Test fun blankApplyWithNullAssetIdIsAccepted() {
        // The viewer's blank form (llpanelface.cpp:4798) — a null-UUID asset id is valid.
        val w = writer(RecordingHttp(successReply()))
        assertTrue(w.queueApply(objectId, 3, Llsd.NIL_UUID))
        assertEquals(1, w.pendingCount)
    }

    @Test fun flushPostsArrayAndParsesSuccess() = runBlocking {
        val http = RecordingHttp(successReply())
        val w = writer(http)
        assertTrue(w.queueModify(objectId, 0, "{}"))
        assertTrue(w.queueApply(objectId, 1, assetId))
        assertTrue(w.flush())
        assertEquals(1, http.posts.size)
        assertEquals(capUrl, http.posts[0].first)
        assertEquals("application/llsd+xml", http.posts[0].third)
        assertEquals(2, elementsOf(http.posts[0].second.toString(Charsets.UTF_8)).size)
        assertEquals(0, w.pendingCount)
    }

    @Test fun flushClearsQueueOnReplyFailure() = runBlocking {
        val http = RecordingHttp(HttpResponse(200, Llsd.toXml(mapOf("success" to false, "message" to "nope")).toByteArray()))
        val w = writer(http)
        w.queueApply(objectId, 0, assetId)
        assertFalse(w.flush())
        assertEquals(0, w.pendingCount) // no retry, no re-queue — the viewer's rule
    }

    @Test fun flushClearsQueueOnTransportFailure() = runBlocking {
        val http = RecordingHttp(HttpResponse(500, ByteArray(0)))
        val w = writer(http)
        w.queueApply(objectId, 0, assetId)
        assertFalse(w.flush())
        assertEquals(0, w.pendingCount)
    }

    @Test fun flushWithoutCapSendsNothing() = runBlocking {
        val http = RecordingHttp(successReply())
        val w = writer(http, cap = null)
        w.queueApply(objectId, 0, assetId)
        assertFalse(w.flush())
        assertTrue(http.posts.isEmpty())
        assertEquals(0, w.pendingCount)
    }

    @Test fun flushWithNothingPendingIsANoopSuccess() = runBlocking {
        val http = RecordingHttp(successReply())
        val w = writer(http)
        assertTrue(w.flush())
        assertTrue(http.posts.isEmpty())
    }

    @Test fun clearEmptiesPendingQueueWithoutSendingHttpRequest() = runBlocking {
        val http = RecordingHttp(successReply())
        val w = writer(http)
        assertTrue(w.queueModify(objectId, 0, """{"materials":[{}]}"""))
        assertTrue(w.queueApply(objectId, 1, assetId))
        assertEquals(2, w.pendingCount)

        w.clear()

        assertEquals(0, w.pendingCount)
        assertFalse(w.flushNeeded)
        assertTrue(http.posts.isEmpty())
        assertTrue(w.flush())
        assertTrue(http.posts.isEmpty())
    }

    @Test fun flushNeededAt255() {
        var calls = 0
        val w = MaterialWriter(RecordingHttp(successReply()), { capUrl }) { calls++ }
        repeat(MAX_MATERIAL_UPDATES - 1) { w.queueApply(objectId, 0, assetId) }
        assertFalse(w.flushNeeded)
        assertEquals(0, calls)
        w.queueApply(objectId, 0, assetId)
        assertTrue(w.flushNeeded)
        assertEquals(1, calls)
        assertEquals(MAX_MATERIAL_UPDATES, w.pendingCount)
    }

    @Test fun toGltfJsonRoundTripsFullMaterial() {
        val m = GltfMaterial(
            baseColor = floatArrayOf(0.5f, 0.25f, 0.125f, 1f),
            metallicFactor = 0.2f, roughnessFactor = 0.8f,
            emissive = floatArrayOf(0.1f, 0.2f, 0.3f),
            alphaMode = AlphaMode.MASK, alphaCutoff = 0.25f, doubleSided = true,
            textures = mapOf(
                TextureSlot.BASE_COLOR to baseUuid,
                TextureSlot.NORMAL to baseUuid,
                TextureSlot.METALLIC_ROUGHNESS to mrUuid,
                TextureSlot.OCCLUSION to mrUuid,
            ),
            transforms = mapOf(
                TextureSlot.BASE_COLOR to TextureTransform(0.1f, 0.2f, 2f, 3f, 0.5f),
                TextureSlot.METALLIC_ROUGHNESS to TextureTransform(),
            ),
            normalScale = 0.4f,
            occlusionStrength = 0.7f,
            emissiveStrength = 3.5f,
        )
        val back = GltfMaterial.parseGltf(m.toGltfJson())
        assertArrayEquals(m.baseColor, back.baseColor, 0.001f)
        assertEquals(m.metallicFactor, back.metallicFactor, 0.001f)
        assertEquals(m.roughnessFactor, back.roughnessFactor, 0.001f)
        assertArrayEquals(m.emissive, back.emissive, 0.001f)
        assertEquals(m.alphaMode, back.alphaMode)
        assertEquals(m.alphaCutoff, back.alphaCutoff, 0.001f)
        assertTrue(back.doubleSided)
        assertEquals(baseUuid, back.textures[TextureSlot.BASE_COLOR])
        assertEquals(mrUuid, back.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(mrUuid, back.textures[TextureSlot.OCCLUSION])
        assertEquals(0.4f, back.normalScale, 0.001f)
        assertEquals(0.7f, back.occlusionStrength, 0.001f)
        assertEquals(3.5f, back.emissiveStrength, 0.001f)
        val xf = back.transforms[TextureSlot.BASE_COLOR]!!
        assertEquals(0.1f, xf.offsetU, 0.001f)
        assertEquals(0.2f, xf.offsetV, 0.001f)
        assertEquals(2f, xf.scaleU, 0.001f)
        assertEquals(3f, xf.scaleV, 0.001f)
        assertEquals(0.5f, xf.rotation, 0.001f)
    }

    @Test fun toGltfJsonOfDefaultMaterialOmitsDefaultsAndParsesBack() {
        val json = GltfMaterial().toGltfJson()
        val obj = Json.parseToJsonElement(json).jsonObject
        val mat = obj["materials"]!!.jsonArray[0].jsonObject
        assertFalse(mat.containsKey("alphaMode"))
        assertFalse(mat.containsKey("doubleSided"))
        assertFalse(mat.containsKey("occlusionTexture"))
        assertFalse(mat.containsKey("extensions"))
        assertFalse(obj.containsKey("textures"))
        assertFalse(obj.containsKey("images"))
        val back = GltfMaterial.parseGltf(json)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), back.baseColor, 0f)
        assertEquals(1f, back.metallicFactor, 0f)
        assertEquals(AlphaMode.OPAQUE, back.alphaMode)
        assertEquals(1f, back.normalScale, 0f)
        assertEquals(0f, back.occlusionStrength, 0f)
        assertEquals(1f, back.emissiveStrength, 0f)
        assertTrue(back.textures.isEmpty())
    }

    @Test fun toGltfJsonReusesMrIndexForPackedOrmAndEmitsSeparateOrStandaloneOcclusion() {
        val occUuid = UUID.fromString("44444444-5555-6666-7777-888888888888")

        // 1. Packed ORM shares a single textures[] / images[] entry and omits default strength 1.0.
        val packed = GltfMaterial(
            textures = mapOf(
                TextureSlot.METALLIC_ROUGHNESS to mrUuid,
                TextureSlot.OCCLUSION to mrUuid,
            ),
            occlusionStrength = 1f,
        )
        val packedJson = packed.toGltfJson()
        val packedObj = Json.parseToJsonElement(packedJson).jsonObject
        assertEquals(1, packedObj["textures"]!!.jsonArray.size)
        assertEquals(1, packedObj["images"]!!.jsonArray.size)
        val packedMat = packedObj["materials"]!!.jsonArray[0].jsonObject
        val packedOcc = packedMat["occlusionTexture"]!!.jsonObject
        assertEquals(
            packedMat["pbrMetallicRoughness"]!!.jsonObject["metallicRoughnessTexture"]!!.jsonObject["index"],
            packedOcc["index"],
        )
        assertFalse(packedOcc.containsKey("strength"))
        val packedBack = GltfMaterial.parseGltf(packedJson)
        assertEquals(mrUuid, packedBack.textures[TextureSlot.OCCLUSION])
        assertEquals(1f, packedBack.occlusionStrength, 0f)

        // 2. Separate occlusionTexture emits a second textures[] / images[] entry with its own transform & strength.
        val occXf = TextureTransform(0.2f, 0.3f, 2f, 3f, 0.4f)
        val separate = GltfMaterial(
            textures = mapOf(
                TextureSlot.METALLIC_ROUGHNESS to mrUuid,
                TextureSlot.OCCLUSION to occUuid,
            ),
            transforms = mapOf(TextureSlot.OCCLUSION to occXf),
            occlusionStrength = 0.6f,
        )
        val separateJson = separate.toGltfJson()
        val separateObj = Json.parseToJsonElement(separateJson).jsonObject
        assertEquals(2, separateObj["textures"]!!.jsonArray.size)
        val separateBack = GltfMaterial.parseGltf(separateJson)
        assertEquals(mrUuid, separateBack.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(occUuid, separateBack.textures[TextureSlot.OCCLUSION])
        assertEquals(0.6f, separateBack.occlusionStrength, 0.001f)
        assertEquals(occXf, separateBack.transforms[TextureSlot.OCCLUSION])

        // 3. Standalone occlusionTexture without metallicRoughnessTexture round-trips cleanly.
        val standalone = GltfMaterial(
            textures = mapOf(TextureSlot.OCCLUSION to occUuid),
            occlusionStrength = 0.45f,
        )
        val standaloneBack = GltfMaterial.parseGltf(standalone.toGltfJson())
        assertNull(standaloneBack.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(occUuid, standaloneBack.textures[TextureSlot.OCCLUSION])
        assertEquals(0.45f, standaloneBack.occlusionStrength, 0.001f)
    }

    @Test fun toGltfJsonRoundTripsOcclusionStrengthValuesWithMetallicRoughnessTexture() {
        val mrTextures = mapOf(TextureSlot.METALLIC_ROUGHNESS to mrUuid)

        // 0f omits occlusionTexture and round-trips to 0f.
        val zeroJson = GltfMaterial(textures = mrTextures, occlusionStrength = 0f).toGltfJson()
        val zeroMat = Json.parseToJsonElement(zeroJson).jsonObject["materials"]!!.jsonArray[0].jsonObject
        assertFalse(zeroMat.containsKey("occlusionTexture"))
        assertEquals(0f, GltfMaterial.parseGltf(zeroJson).occlusionStrength, 0f)

        // 0.7f emits occlusionTexture with explicit strength and round-trips to 0.7f.
        val partialJson = GltfMaterial(textures = mrTextures, occlusionStrength = 0.7f).toGltfJson()
        val partialOcc = Json.parseToJsonElement(partialJson).jsonObject["materials"]!!.jsonArray[0].jsonObject["occlusionTexture"]!!.jsonObject
        assertEquals(0.7f, partialOcc["strength"]!!.toString().toFloat(), 0.001f)
        assertEquals(0.7f, GltfMaterial.parseGltf(partialJson).occlusionStrength, 0.001f)

        // 1f emits occlusionTexture without redundant strength and round-trips to 1f.
        val fullJson = GltfMaterial(textures = mrTextures, occlusionStrength = 1f).toGltfJson()
        val fullOcc = Json.parseToJsonElement(fullJson).jsonObject["materials"]!!.jsonArray[0].jsonObject["occlusionTexture"]!!.jsonObject
        assertFalse(fullOcc.containsKey("strength"))
        assertEquals(1f, GltfMaterial.parseGltf(fullJson).occlusionStrength, 0f)
    }

    @Test fun simObjectResolvedFaceCountMatchesPrimGeometrySculptAndMesh() {
        val box = SimObject(localId = 1L, params = PrimParams(pathCurve = 0x10, profileCurve = 1))
        assertEquals(6, box.resolvedFaceCount())

        val cylinder = SimObject(localId = 2L, params = PrimParams(pathCurve = 0x10, profileCurve = 0))
        assertEquals(3, cylinder.resolvedFaceCount())

        val sphere = SimObject(localId = 3L, params = PrimParams(pathCurve = 0x20, profileCurve = 5))
        assertEquals(1, sphere.resolvedFaceCount())

        val sculpt = SimObject(localId = 4L, sculpt = SculptInfo(assetId, type = 1))
        assertEquals(1, sculpt.resolvedFaceCount())

        val mesh = SimObject(localId = 5L, sculpt = SculptInfo(assetId, type = 5))
        assertEquals(8, mesh.resolvedFaceCount())
        assertEquals(4, mesh.resolvedFaceCount(meshFaceCount = 4))
    }

    @Test fun commitFacesMaterialEditBatchesValidFacesInSingleHttpPost() = runBlocking {
        val sim = FakeSim()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val modifyCapUrl = "http://sim.test/cap/modify-material-params"
        var modifyReply = successReply()
        val modifyPosts = ArrayList<ByteArray>()
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(
                    200,
                    Llsd.toXml(mapOf("ModifyMaterialParams" to modifyCapUrl)).toByteArray(),
                )

                modifyCapUrl -> {
                    modifyPosts += body
                    modifyReply
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val session = ViewerSession(
            http = http,
            scope = scope,
            endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
        )
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 42,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "Test",
                lastName = "Builder",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = null,
                inventorySkeleton = emptyList(),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "ModifyMaterialParams") {
                "ModifyMaterialParams" in it
            }
            assertEquals(modifyCapUrl, session.capabilities.value["ModifyMaterialParams"])

            val mat = GltfMaterial(metallicFactor = 0.65f, roughnessFactor = 0.35f)
            assertTrue(session.commitFacesMaterialEdit(objectId, listOf(0, 1, 2, 3, 4, 5), mat))
            assertEquals(1, modifyPosts.size)
            val elements = elementsOf(modifyPosts[0].toString(Charsets.UTF_8))
            assertEquals(6, elements.size)
            assertEquals(listOf(0, 1, 2, 3, 4, 5), elements.map { it["side"] })
            assertTrue(elements.all { it["object_id"] == objectId && it.containsKey("gltf_json") && !it.containsKey("asset_id") })

            // Empty or all-negative sides must not send an HTTP POST.
            assertFalse(session.commitFacesMaterialEdit(objectId, emptyList(), mat))
            assertFalse(session.commitFacesMaterialEdit(objectId, listOf(-1, -2), mat))
            assertEquals(1, modifyPosts.size)

            // Simulator rejection returns false and clears in-flight guard for subsequent commits.
            modifyReply = HttpResponse(200, Llsd.toXml(mapOf("success" to false, "message" to "denied")).toByteArray())
            assertFalse(session.commitFacesMaterialEdit(objectId, listOf(0, 1, 2, 3, 4, 5), mat))
            assertEquals(2, modifyPosts.size)

            modifyReply = successReply()
            assertTrue(session.commitFacesMaterialEdit(objectId, listOf(0), mat))
            assertEquals(3, modifyPosts.size)
        } finally {
            scope.cancel()
            sim.close()
        }
    }
}
