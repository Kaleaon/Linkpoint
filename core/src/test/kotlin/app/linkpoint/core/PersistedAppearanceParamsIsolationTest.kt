package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ShapeSaveResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class PersistedAppearanceParamsIsolationTest {

    private fun decodeAgentSetAppearanceVisualParams(body: ByteArray): ByteArray {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val _ = r.u32() // SerialNum
        val _ = r.vec3() // Size
        val wearableCount = r.u8()
        repeat(wearableCount) {
            val _ = r.uuid() // CacheID
            val _ = r.u8() // TextureIndex
        }
        val _ = r.bin2() // TextureEntry
        val vpCount = r.u8()
        return ByteArray(vpCount) { r.u8().toByte() }
    }

    private fun buildNonSsaLogin(
        sim: FakeSim,
        rootId: UUID,
        cofId: UUID,
        bodyPartsId: UUID,
        secureId: UUID,
    ): LoginResult = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = secureId.toString(),
        circuitCode = 6161,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Legacy",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256000,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", ViewerSession.FT_CURRENT_OUTFIT, 2),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun launchLegacyResponders(
        sim: FakeSim,
        scope: CoroutineScope,
        secureId: UUID,
        onUploaded: (UUID, ByteArray) -> Unit = { _, _ -> },
    ): List<Job> {
        var handledUploads = 0
        val uploadJob = scope.launch {
            var nextXferId = 9501L
            while (true) {
                val req = sim.awaitState(what = "AssetUploadRequest #$handledUploads") { s ->
                    s.packets.filter { it.first == Msg.AssetUploadRequest }.getOrNull(handledUploads)
                }
                val idx = handledUploads++
                val r = WireReader(req.second)
                val txId = r.uuid()
                val assetType = r.u8()
                val _ = r.bool()
                val _ = r.bool()
                val inlineData = r.bin2()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                val receivedBytes = if (inlineData.isNotEmpty()) {
                    inlineData
                } else {
                    val xferId = nextXferId++
                    sim.inject(
                        Messages.requestXfer(
                            xferId = xferId,
                            filename = "",
                            filePath = 0,
                            deleteOnCompletion = false,
                            useBigPackets = false,
                            vFileId = expectedAsset,
                            vFileType = assetType,
                        ),
                    )
                    val out = ByteArrayOutputStream()
                    var nextPkt = 0
                    while (true) {
                        val pkt = sim.awaitState(what = "SendXferPacket $xferId#$nextPkt") { s ->
                            s.packets.asSequence()
                                .filter { it.first == Msg.SendXferPacket }
                                .map { Messages.parse(Msg.SendXferPacket, it.second) as Incoming.SendXferPacket }
                                .firstOrNull { it.xferId == xferId && it.packetNum == nextPkt }
                        }
                        if (pkt.packetNum == 0) out.write(pkt.data, 4, pkt.data.size - 4) else out.write(pkt.data)
                        sim.inject(Messages.confirmXferPacket(xferId, pkt.packetNum.toLong()))
                        if (pkt.isLastPacket) break
                        nextPkt++
                    }
                    out.toByteArray()
                }
                onUploaded(expectedAsset, receivedBytes)
                sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray(), true))
                val updatePkt = sim.awaitState(what = "UpdateInventoryItem #$idx") { s ->
                    s.packets.filter { it.first == Msg.UpdateInventoryItem }.getOrNull(idx)
                }
                sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updatePkt.second, expectedAsset))
            }
        }
        var handledCreates = 0
        val createJob = scope.launch {
            while (true) {
                val pkt = sim.awaitState(what = "CreateInventoryItem #$handledCreates") { s ->
                    s.packets.filter { it.first == Msg.CreateInventoryItem }.getOrNull(handledCreates)
                }
                handledCreates++
                val created = parseCreateInventoryItem(pkt.second)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = created.transactionId,
                        callbackId = created.callbackId,
                        item = InventoryItem(
                            id = UUID.randomUUID(),
                            parentId = created.folderId,
                            name = created.name,
                            assetType = created.assetType,
                            invType = created.invType,
                            description = created.description,
                            assetId = null,
                            flags = created.wearableType,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = created.nextOwnerMask,
                        ),
                    ),
                )
            }
        }
        var handledCached = 0
        val cachedJob = scope.launch {
            while (true) {
                val pkt = sim.awaitState(what = "AgentCachedTexture #$handledCached") { s ->
                    s.packets.filter { it.first == Msg.AgentCachedTexture }.getOrNull(handledCached)
                }
                handledCached++
                val r = WireReader(pkt.second)
                val _ = r.uuid() // AgentID
                val _ = r.uuid() // SessionID
                val serial = r.s32()
                val count = r.u8()
                val hashes = List(count) {
                    val id = r.uuid()
                    val idx = r.u8()
                    idx to id
                }
                val w = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .s32(serial)
                    .u8(hashes.size)
                for ((idx, _) in hashes) {
                    w.uuid(UUID.randomUUID()).u8(idx).str1("")
                }
                sim.inject(Outgoing(Msg.AgentCachedTextureResponse, w.toByteArray(), true))
            }
        }
        var handledLinks = 0
        val linkJob = scope.launch {
            while (true) {
                val pkt = sim.awaitState(what = "LinkInventoryItem #$handledLinks") { s ->
                    s.packets.filter { it.first == Msg.LinkInventoryItem }.getOrNull(handledLinks)
                }
                handledLinks++
                val r = WireReader(pkt.second)
                val _ = r.uuid() // AgentID
                val _ = r.uuid() // SessionID
                val callbackId = r.u32()
                val folderId = r.uuid()
                val transactionId = r.uuid()
                val oldItemId = r.uuid()
                val assetType = r.u8()
                val invType = r.u8()
                val name = r.str1()
                val description = r.str1()
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = transactionId,
                        callbackId = callbackId,
                        item = InventoryItem(
                            id = UUID.randomUUID(),
                            parentId = folderId,
                            name = name,
                            assetType = assetType,
                            invType = invType,
                            description = description,
                            assetId = oldItemId,
                            flags = 0,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
            }
        }
        return listOf(uploadJob, createJob, cachedJob, linkJob)
    }

    @Test
    fun nonAuthoritativePreviewPreservesPersistedVisualParamsInSceneStore() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val persisted = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 100.toByte()
        }
        val preview = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 225.toByte()
        }

        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = persisted,
                appearanceVersion = 1,
                cofVersion = 2,
                hoverHeight = Vec3.ZERO,
                authoritative = true,
            ),
        )
        val afterAuth = store.avatarAppearance(avatarId)!!
        assertEquals(100, afterAuth.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF)
        assertEquals(100, afterAuth.persistedVisualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF)

        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = preview,
                appearanceVersion = 1,
                cofVersion = 2,
                hoverHeight = Vec3.ZERO,
                authoritative = false,
            ),
        )
        val afterPreview = store.avatarAppearance(avatarId)!!
        assertEquals(225, afterPreview.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF)
        assertEquals(
            "Non-authoritative preview must preserve last authoritative persistedVisualParams",
            100,
            afterPreview.persistedVisualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF,
        )

        val stateA = AvatarAppearanceState(avatarId = avatarId, visualParams = preview, persistedVisualParams = persisted)
        val stateB = AvatarAppearanceState(avatarId = avatarId, visualParams = preview, persistedVisualParams = preview)
        assertNotEquals(stateA, stateB)

        val nextPersisted = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 140.toByte()
        }
        store.commitPersistedVisualParams(
            avatarId = avatarId,
            persistedVisualParams = nextPersisted,
            previewVisualParams = preview,
        )
        val afterCommit = store.avatarAppearance(avatarId)!!
        assertEquals(140, afterCommit.persistedVisualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF)
        assertEquals(225, afterCommit.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF)
    }

    @Test
    fun nonSsaSkinSaveAndCopyTransmitOnlyPersistedBaselinePlusSkinEditsWhileKeepingDirtyShapePreview(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val secureId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val shapeAssetId = UUID.randomUUID()
        val skinItemId = UUID.randomUUID()
        val skinAssetId = UUID.randomUUID()

        val skinSlider = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        val skinIdx = skinSlider.paramIndex
        val shapeIdx = VisualParams.IDX_HEIGHT

        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "My Shape")
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "My Skin")
            .withSliderNormalized(skinSlider, 60f / 255f)
        val uploadedAssets = java.util.concurrent.ConcurrentHashMap<UUID, ByteArray>()

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, baseShape.serializeBytes())

                url.contains("bodypart_id=$skinAssetId") -> HttpResponse(200, baseSkin.serializeBytes())

                else -> {
                    val matched = uploadedAssets.entries.firstOrNull { url.contains(it.key.toString()) }
                    if (matched != null) HttpResponse(200, matched.value) else HttpResponse(404, ByteArray(0))
                }
            }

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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            "ViewerAsset" to "http://sim.test/asset",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to cofId,
                                    "version" to 2,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                                mapOf(
                                    "folder_id" to bodyPartsId,
                                    "version" to 2,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to shapeItemId,
                                            "parent_id" to bodyPartsId,
                                            "name" to "My Shape",
                                            "type" to 13,
                                            "inv_type" to 18,
                                            "asset_id" to shapeAssetId,
                                            "flags" to WearableType.SHAPE.code,
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                                "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            ),
                                        ),
                                        mapOf(
                                            "item_id" to skinItemId,
                                            "parent_id" to bodyPartsId,
                                            "name" to "My Skin",
                                            "type" to 13,
                                            "inv_type" to 18,
                                            "asset_id" to skinAssetId,
                                            "flags" to WearableType.SKIN.code,
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                                "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope, udpLinkReplyTimeoutMs = 2_000L)
            val responders = launchLegacyResponders(sim, scope, secureId) { id, bytes ->
                uploadedAssets[id] = bytes
            }
            try {
                session.connect(buildNonSsaLogin(sim, rootId, cofId, bodyPartsId, secureId))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }
                val wearablesPacket = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(2)
                    .uuid(shapeItemId).uuid(shapeAssetId).u8(WearableType.SHAPE.code)
                    .uuid(skinItemId).uuid(skinAssetId).u8(WearableType.SKIN.code)
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesPacket.toByteArray(), true))
                val _ = session.wornWearables.awaitState(what = "initial wearables") {
                    it[WearableType.SHAPE]?.any { w -> w.itemId == shapeItemId } == true &&
                        it[WearableType.SKIN]?.any { w -> w.itemId == skinItemId } == true
                }
                val _ = sim.awaitState(what = "initial login AgentSetAppearance") { s ->
                    s.packets.firstOrNull { it.first == Msg.AgentSetAppearance }
                }
                session.fetchInventoryFolder(bodyPartsId)

                // Authoritative baseline from simulator: SHAPE height = 100, SKIN = 60.
                val persistedBaseline = VisualParams.defaultParams().also {
                    it[shapeIdx] = 100.toByte()
                    it[skinIdx] = 60.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = persistedBaseline,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                    authoritative = true,
                )

                // Local unsaved draft edits on BOTH SHAPE (height=220) and SKIN (195).
                val combinedDraftPreview = persistedBaseline.copyOf().also {
                    it[shapeIdx] = 220.toByte()
                    it[skinIdx] = 195.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = combinedDraftPreview,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                    authoritative = false,
                )
                session.setDirtyAppearanceSlots(setOf(WearableType.SHAPE, WearableType.SKIN))

                val beforeInPlaceCount = sim.packets.count { it.first == Msg.AgentSetAppearance }
                val editedSkin = baseSkin.withSliderNormalized(skinSlider, 195f / 255f)
                val _ = session.saveWearableInPlace(
                    wearableType = WearableType.SKIN,
                    wearable = editedSkin,
                    visualParams = combinedDraftPreview,
                )
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                val inPlacePkt = sim.awaitState(what = "in-place AgentSetAppearance") { s ->
                    s.packets.filter { it.first == Msg.AgentSetAppearance }.takeIf { it.size > beforeInPlaceCount }?.last()
                }
                val inPlaceSent = decodeAgentSetAppearanceVisualParams(inPlacePkt.second)
                assertEquals("Transmitted SKIN byte must reflect saved SKIN edit", 195, inPlaceSent[skinIdx].toInt() and 0xFF)
                assertEquals(
                    "Transmitted SHAPE height must stay at persisted baseline (100), not dirty preview (220)",
                    100,
                    inPlaceSent[shapeIdx].toInt() and 0xFF,
                )
                val stateAfterInPlace = session.scene.avatarAppearance(sim.agent)!!
                assertEquals(100, stateAfterInPlace.persistedVisualParams[shapeIdx].toInt() and 0xFF)
                assertEquals(195, stateAfterInPlace.persistedVisualParams[skinIdx].toInt() and 0xFF)
                assertEquals(
                    "Local 3D preview must still render unsaved dirty SHAPE height",
                    220,
                    stateAfterInPlace.visualParams[shapeIdx].toInt() and 0xFF,
                )
                assertEquals(setOf(WearableType.SHAPE), session.dirtyAppearanceSlots.value)

                // Now edit SKIN again (211) and Save As Copy while SHAPE (220) is still dirty.
                val combinedDraftPreview2 = stateAfterInPlace.visualParams.copyOf().also {
                    it[skinIdx] = 211.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = combinedDraftPreview2,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                    authoritative = false,
                )
                session.setDirtyAppearanceSlots(setOf(WearableType.SHAPE, WearableType.SKIN))

                val beforeCopyCount = sim.packets.count { it.first == Msg.AgentSetAppearance }
                val editedSkinCopy = baseSkin.withSliderNormalized(skinSlider, 211f / 255f)
                val _ = session.saveWearableAsCopy(
                    wearableType = WearableType.SKIN,
                    wearable = editedSkinCopy,
                    newName = "My Skin (Copy)",
                    visualParams = combinedDraftPreview2,
                )
                assertTrue(session.appearanceSyncState.value is AppearanceSyncState.Succeeded)
                val copyPkt = sim.awaitState(what = "copy AgentSetAppearance") { s ->
                    s.packets.filter { it.first == Msg.AgentSetAppearance }.takeIf { it.size > beforeCopyCount }?.last()
                }
                val copySent = decodeAgentSetAppearanceVisualParams(copyPkt.second)
                assertEquals("Transmitted SKIN byte must reflect copied SKIN edit", 211, copySent[skinIdx].toInt() and 0xFF)
                assertEquals(
                    "Transmitted SHAPE height on Save As Copy must stay at persisted baseline (100)",
                    100,
                    copySent[shapeIdx].toInt() and 0xFF,
                )
                val stateAfterCopy = session.scene.avatarAppearance(sim.agent)!!
                assertEquals(100, stateAfterCopy.persistedVisualParams[shapeIdx].toInt() and 0xFF)
                assertEquals(211, stateAfterCopy.persistedVisualParams[skinIdx].toInt() and 0xFF)
                assertEquals(220, stateAfterCopy.visualParams[shapeIdx].toInt() and 0xFF)
                assertEquals(setOf(WearableType.SHAPE), session.dirtyAppearanceSlots.value)
            } finally {
                responders.forEach { it.cancel() }
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun legacyRebakeAndHoverFallbackTransmitPersistedParamsNotPreviewDraft(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val secureId = UUID.randomUUID()

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when (url) {
                "http://sim.test/seed" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope)
            val responders = launchLegacyResponders(sim, scope, secureId)
            try {
                session.connect(buildNonSsaLogin(sim, rootId, cofId, bodyPartsId, secureId))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }

                val skinIdx = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }.paramIndex
                val shapeIdx = VisualParams.IDX_HEIGHT

                val persisted = VisualParams.defaultParams().also {
                    it[shapeIdx] = 105.toByte()
                    it[skinIdx] = 65.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = persisted,
                    appearanceVersion = 1,
                    cofVersion = 1,
                    hoverHeight = Vec3.ZERO,
                    authoritative = true,
                )

                // Apply unsaved preview draft edits.
                val previewDraft = persisted.copyOf().also {
                    it[shapeIdx] = 235.toByte()
                    it[skinIdx] = 205.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = previewDraft,
                    appearanceVersion = 1,
                    cofVersion = 1,
                    hoverHeight = Vec3.ZERO,
                    authoritative = false,
                )

                // 1. Hover-height fallback (no AgentPreferences cap -> sendAgentSetAppearance()).
                val beforeHover = sim.packets.count { it.first == Msg.AgentSetAppearance }
                session.setLocalHoverHeight(0.25f, syncToGrid = true)
                val hoverPkt = sim.awaitState(timeoutMs = 4_000, what = "hover AgentSetAppearance") { s ->
                    s.packets.filter { it.first == Msg.AgentSetAppearance }.getOrNull(beforeHover)
                }
                val hoverSent = decodeAgentSetAppearanceVisualParams(hoverPkt.second)
                assertEquals("Hover fallback must transmit persisted SHAPE height", 105, hoverSent[shapeIdx].toInt() and 0xFF)
                assertEquals("Hover fallback must transmit persisted SKIN byte", 65, hoverSent[skinIdx].toInt() and 0xFF)

                // 2. Manual legacy rebake (performLegacyBake(visualParamsOverride = null)).
                val beforeRebake = sim.packets.count { it.first == Msg.AgentSetAppearance }
                session.rebakeAvatarTextures()
                val rebakePkt = sim.awaitState(timeoutMs = 4_000, what = "rebake AgentSetAppearance") { s ->
                    s.packets.filter { it.first == Msg.AgentSetAppearance }.getOrNull(beforeRebake)
                }
                val rebakeSent = decodeAgentSetAppearanceVisualParams(rebakePkt.second)
                assertEquals("Legacy rebake must transmit persisted SHAPE height", 105, rebakeSent[shapeIdx].toInt() and 0xFF)
                assertEquals("Legacy rebake must transmit persisted SKIN byte", 65, rebakeSent[skinIdx].toInt() and 0xFF)
            } finally {
                responders.forEach { it.cancel() }
                session.logout()
                scope.cancel()
            }
        }
    }

    @Test
    fun saveWornShapeAndSaveWornShapeAsUpdatePersistedBaselineWithoutLeakingDirtySkinEdits(): Unit = runBlocking {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val bodyPartsId = UUID.randomUUID()
        val secureId = UUID.randomUUID()
        val shapeItemId = UUID.randomUUID()
        val shapeAssetId = UUID.randomUUID()

        val skinSlider = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        val skinIdx = skinSlider.paramIndex
        val shapeIdx = VisualParams.IDX_HEIGHT

        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "My Shape")
        val uploadedAssets = java.util.concurrent.ConcurrentHashMap<UUID, ByteArray>()

        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                url.contains("bodypart_id=$shapeAssetId") -> HttpResponse(200, baseShape.serializeBytes())

                else -> {
                    val matched = uploadedAssets.entries.firstOrNull { url.contains(it.key.toString()) }
                    if (matched != null) HttpResponse(200, matched.value) else HttpResponse(404, ByteArray(0))
                }
            }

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
                    Llsd.toXml(
                        mapOf(
                            "FetchInventoryDescendents2" to "http://sim.test/fetch",
                            "ViewerAsset" to "http://sim.test/asset",
                        ),
                    ).toByteArray(),
                )

                "http://sim.test/fetch" -> HttpResponse(
                    200,
                    Llsd.toXml(
                        mapOf(
                            "folders" to listOf(
                                mapOf(
                                    "folder_id" to cofId,
                                    "version" to 2,
                                    "categories" to emptyList<Any>(),
                                    "items" to emptyList<Any>(),
                                ),
                                mapOf(
                                    "folder_id" to bodyPartsId,
                                    "version" to 2,
                                    "categories" to emptyList<Any>(),
                                    "items" to listOf(
                                        mapOf(
                                            "item_id" to shapeItemId,
                                            "parent_id" to bodyPartsId,
                                            "name" to "My Shape",
                                            "type" to 13,
                                            "inv_type" to 18,
                                            "asset_id" to shapeAssetId,
                                            "flags" to WearableType.SHAPE.code,
                                            "permissions" to mapOf(
                                                "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                                "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        FakeSim().use { sim ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(fakeHttp, scope, udpLinkReplyTimeoutMs = 2_000L)
            val responders = launchLegacyResponders(sim, scope, secureId) { id, bytes ->
                uploadedAssets[id] = bytes
            }
            try {
                session.connect(buildNonSsaLogin(sim, rootId, cofId, bodyPartsId, secureId))
                val _ = session.state.awaitState(what = "CONNECTED") { it == ConnectionState.CONNECTED }
                val wearablesPacket = WireWriter()
                    .uuid(sim.agent)
                    .uuid(UUID.randomUUID())
                    .u32(1L)
                    .u8(1)
                    .uuid(shapeItemId).uuid(shapeAssetId).u8(WearableType.SHAPE.code)
                sim.inject(Outgoing(Msg.AgentWearablesUpdate, wearablesPacket.toByteArray(), true))
                val _ = session.wornWearables.awaitState(what = "initial shape") {
                    it[WearableType.SHAPE]?.any { w -> w.itemId == shapeItemId } == true
                }
                val _ = sim.awaitState(what = "initial login AgentSetAppearance") { s ->
                    s.packets.firstOrNull { it.first == Msg.AgentSetAppearance }
                }
                session.fetchInventoryFolder(bodyPartsId)

                val persistedBaseline = VisualParams.defaultParams().also {
                    it[shapeIdx] = 100.toByte()
                    it[skinIdx] = 60.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = persistedBaseline,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                    authoritative = true,
                )

                // Both SHAPE (height=205) and SKIN (220) have unsaved local edits.
                val combinedPreview = persistedBaseline.copyOf().also {
                    it[shapeIdx] = 205.toByte()
                    it[skinIdx] = 220.toByte()
                }
                val _ = session.scene.applyAvatarAppearance(
                    avatarId = sim.agent,
                    textureEntryBytes = ByteArray(0),
                    visualParams = combinedPreview,
                    appearanceVersion = 1,
                    cofVersion = 2,
                    hoverHeight = Vec3.ZERO,
                    authoritative = false,
                )

                // 1. saveWornShape must transmit SHAPE height=205 and persisted SKIN=60 (not dirty 220).
                val beforeSaveShape = sim.packets.count { it.first == Msg.AgentSetAppearance }
                val inPlaceRes = session.saveWornShape(combinedPreview)
                assertTrue("saveWornShape must succeed: $inPlaceRes", inPlaceRes is ShapeSaveResult.Success)
                val inPlacePkt = sim.awaitState(what = "saveWornShape AgentSetAppearance") { s ->
                    s.packets.filter { it.first == Msg.AgentSetAppearance }.takeIf { it.size > beforeSaveShape }?.last()
                }
                val inPlaceSent = decodeAgentSetAppearanceVisualParams(inPlacePkt.second)
                assertEquals(205, inPlaceSent[shapeIdx].toInt() and 0xFF)
                assertEquals("saveWornShape must not leak dirty SKIN byte", 60, inPlaceSent[skinIdx].toInt() and 0xFF)
                val afterSaveShape = session.scene.avatarAppearance(sim.agent)!!
                assertEquals(205, afterSaveShape.persistedVisualParams[shapeIdx].toInt() and 0xFF)
                assertEquals(60, afterSaveShape.persistedVisualParams[skinIdx].toInt() and 0xFF)
                assertEquals("Local preview must retain dirty SKIN byte", 220, afterSaveShape.visualParams[skinIdx].toInt() and 0xFF)

                // 2. saveWornShapeAs must transmit SHAPE height=175 and persisted SKIN=60 (not dirty 220).
                val combinedPreview2 = afterSaveShape.visualParams.copyOf().also {
                    it[shapeIdx] = 175.toByte()
                }
                val beforeSaveShapeAs = sim.packets.count { it.first == Msg.AgentSetAppearance }
                val copyRes = session.saveWornShapeAs("Custom Shape Copy", combinedPreview2)
                assertTrue("saveWornShapeAs must succeed: $copyRes", copyRes is ShapeSaveResult.Success)
                val copyPkt = sim.awaitState(what = "saveWornShapeAs AgentSetAppearance") { s ->
                    s.packets.filter { it.first == Msg.AgentSetAppearance }.takeIf { it.size > beforeSaveShapeAs }?.last()
                }
                val copySent = decodeAgentSetAppearanceVisualParams(copyPkt.second)
                assertEquals(175, copySent[shapeIdx].toInt() and 0xFF)
                assertEquals("saveWornShapeAs must not leak dirty SKIN byte", 60, copySent[skinIdx].toInt() and 0xFF)
                val afterSaveShapeAs = session.scene.avatarAppearance(sim.agent)!!
                assertEquals(175, afterSaveShapeAs.persistedVisualParams[shapeIdx].toInt() and 0xFF)
                assertEquals(60, afterSaveShapeAs.persistedVisualParams[skinIdx].toInt() and 0xFF)
                assertEquals(220, afterSaveShapeAs.visualParams[skinIdx].toInt() and 0xFF)
            } finally {
                responders.forEach { it.cancel() }
                session.logout()
                scope.cancel()
            }
        }
    }
}
