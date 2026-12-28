package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ChatDraftKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class CockpitDragAndDropTest {

    private val rootId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val trashId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val objectsFolderId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherId = UUID.fromString("22222222-2222-2222-2222-222222222222")

    private fun testInventory(vararg items: InventoryItem): InventoryState {
        val folders = mapOf(
            rootId to InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1),
            trashId to InventoryFolder(id = trashId, parentId = rootId, name = "Trash", typeDefault = 14, version = 1),
            objectsFolderId to InventoryFolder(id = objectsFolderId, parentId = rootId, name = "Objects", typeDefault = 6, version = 1),
        )
        val grouped = items.groupBy { it.parentId }
        return InventoryState(
            rootId = rootId,
            folders = folders,
            items = grouped,
        )
    }

    private fun testItem(
        id: UUID = UUID.randomUUID(),
        parentId: UUID = objectsFolderId,
        name: String = "Chair",
        assetType: Int = InventoryActionLogic.ASSET_OBJECT,
        assetId: UUID? = UUID.randomUUID(),
        ownerMask: Long = ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_TRANSFER,
    ): InventoryItem = InventoryItem(
        id = id,
        parentId = parentId,
        name = name,
        assetType = assetType,
        invType = assetType,
        description = "",
        assetId = assetId,
        ownerMask = ownerMask,
    )

    private fun testPickHit(
        localId: Long = 42L,
        fullId: UUID = UUID.randomUUID(),
        faceIndex: Int = 2,
        isAvatar: Boolean = false,
    ): PickHit = PickHit(
        obj = SimObject(
            localId = localId,
            fullId = fullId,
            pcode = if (isAvatar) 47 else 9,
        ),
        distance = 3.5f,
        worldPoint = Vec3(128f, 128f, 25f),
        localPoint = Vec3.ZERO,
        faceIndex = faceIndex,
        uv = Vec3.ZERO,
        isAvatar = isAvatar,
        fullId = fullId,
    )

    @Test
    fun payloadEncodeDecodeRoundTripsAndPreservesPipeCharacters() {
        val id = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val payload = InventoryDragPayload(
            itemId = id,
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            name = "Wood | Oak | Plank",
        )
        val decoded = InventoryDragPayload.decode(payload.encode())
        assertEquals(payload, decoded)
    }

    @Test
    fun payloadDecodeRejectsMalformedInputs() {
        assertNull(InventoryDragPayload.decode(null))
        assertNull(InventoryDragPayload.decode(""))
        assertNull(InventoryDragPayload.decode("wrong-prefix|${UUID.randomUUID()}|6|Chair"))
        assertNull(InventoryDragPayload.decode("linkpoint-inv-v1|not-a-uuid|6|Chair"))
        assertNull(InventoryDragPayload.decode("linkpoint-inv-v1|${UUID.randomUUID()}|NaN|Chair"))
        assertNull(InventoryDragPayload.decode("linkpoint-inv-v1|${UUID.randomUUID()}|6"))
    }

    @Test
    fun worldDropRezzesObjectAndBlocksWhenRlvaForbidsRez() {
        val item = testItem(name = "Wooden Chair", assetType = InventoryActionLogic.ASSET_OBJECT)
        val inv = testInventory(item)
        val payload = InventoryDragPayload.fromItem(item, inv)

        val rezAction = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = testPickHit(),
            hitTargetName = "Floor",
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(rezAction is WorldDropAction.RezObject)
        assertEquals(item.id, (rezAction as WorldDropAction.RezObject).item.id)

        val blocked = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = testPickHit(),
            hitTargetName = "Floor",
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = true,
            rlvaAllowsRez = false,
        )
        assertTrue(blocked is WorldDropAction.Rejected)
    }

    @Test
    fun worldDropAttachesObjectWhenDroppedOnSelfAvatar() {
        val item = testItem(name = "HUD Ring", assetType = InventoryActionLogic.ASSET_OBJECT)
        val inv = testInventory(item)
        val payload = InventoryDragPayload.fromItem(item, inv)
        val selfHit = testPickHit(fullId = selfId, isAvatar = true)

        val wearAction = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = selfHit,
            hitTargetName = "Self",
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(wearAction is WorldDropAction.WearItem)
    }

    @Test
    fun worldDropAppliesTextureOnlyToModifiablePrimFace() {
        val texAssetId = UUID.randomUUID()
        val item = testItem(name = "Brick", assetType = InventoryActionLogic.ASSET_TEXTURE, assetId = texAssetId)
        val inv = testInventory(item)
        val payload = InventoryDragPayload.fromItem(item, inv)
        val primHit = testPickHit(localId = 99L, faceIndex = 3, isAvatar = false)

        val modifiableProps = ObjectPropertiesInfo(
            objectId = primHit.fullId!!,
            ownerId = selfId,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY,
        )
        val applied = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = primHit,
            hitTargetName = "Wall",
            hitInspectInfo = modifiableProps,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(applied is WorldDropAction.ApplyTexture)
        val applyTex = applied as WorldDropAction.ApplyTexture
        assertEquals(texAssetId, applyTex.textureAssetId)
        assertEquals(99L, applyTex.targetLocalId)
        assertEquals(3, applyTex.faceIndex)

        val unmodifiableProps = ObjectPropertiesInfo(
            objectId = primHit.fullId!!,
            ownerId = otherId,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY,
            everyoneMask = 0L,
            groupMask = 0L,
        )
        val denied = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = primHit,
            hitTargetName = "Wall",
            hitInspectInfo = unmodifiableProps,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(denied is WorldDropAction.Rejected)

        val noHit = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = null,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(noHit is WorldDropAction.Rejected)

        val uncachedProps = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = primHit,
            hitTargetName = "Wall",
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(uncachedProps is WorldDropAction.Rejected)
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_drop_err_checking_permissions),
            (uncachedProps as WorldDropAction.Rejected).reason,
        )
    }

    @Test
    fun worldDropWearsClothingUnlessBlockedByRlvaOrTrash() {
        val shirt = testItem(name = "Jacket", assetType = InventoryActionLogic.ASSET_CLOTHING)
        val trashShirt = testItem(parentId = trashId, name = "Old Jacket", assetType = InventoryActionLogic.ASSET_CLOTHING)
        val inv = testInventory(shirt, trashShirt)

        val wear = CockpitDropRouter.resolveWorldDropAction(
            payload = InventoryDragPayload.fromItem(shirt, inv),
            inv = inv,
            isConnected = true,
            hit = null,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(wear is WorldDropAction.WearItem)

        val rlvaBlocked = CockpitDropRouter.resolveWorldDropAction(
            payload = InventoryDragPayload.fromItem(shirt, inv),
            inv = inv,
            isConnected = true,
            hit = null,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = true,
            rlvaAllowsAddOutfit = false,
        )
        assertTrue(rlvaBlocked is WorldDropAction.Rejected)

        val trashBlocked = CockpitDropRouter.resolveWorldDropAction(
            payload = InventoryDragPayload.fromItem(trashShirt, inv),
            inv = inv,
            isConnected = true,
            hit = null,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(trashBlocked is WorldDropAction.Rejected)
    }

    @Test
    fun chatDropRoutesLandmarkToSlurlAndTransferableItemToImShare() {
        val landmark = testItem(name = "Ahern Plaza", assetType = InventoryActionLogic.ASSET_LANDMARK)
        val transferable = testItem(
            name = "Gift Box",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            ownerMask = ObjectPermissionsLogic.PERM_TRANSFER,
        )
        val noTransfer = testItem(
            name = "Personal Bike",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            ownerMask = ObjectPermissionsLogic.PERM_COPY,
        )
        val inv = testInventory(landmark, transferable, noTransfer)

        val lmAction = CockpitDropRouter.resolveChatDropAction(
            payload = InventoryDragPayload.fromItem(landmark, inv),
            inv = inv,
            isConnected = true,
            activeImRecipient = null,
            selfId = selfId,
            rlvaEnabled = false,
            rlvaAllowsShare = true,
        )
        assertTrue(lmAction is ChatDropAction.InsertLandmarkSlurl)

        val shareAction = CockpitDropRouter.resolveChatDropAction(
            payload = InventoryDragPayload.fromItem(transferable, inv),
            inv = inv,
            isConnected = true,
            activeImRecipient = otherId to "Alice",
            selfId = selfId,
            rlvaEnabled = false,
            rlvaAllowsShare = true,
        )
        assertTrue(shareAction is ChatDropAction.ShareItemWithImRecipient)
        val share = shareAction as ChatDropAction.ShareItemWithImRecipient
        assertEquals(otherId, share.recipientId)
        assertEquals("Alice", share.recipientName)
        assertTrue(share.requiresNoCopyConfirm)

        val noImAction = CockpitDropRouter.resolveChatDropAction(
            payload = InventoryDragPayload.fromItem(transferable, inv),
            inv = inv,
            isConnected = true,
            activeImRecipient = null,
            selfId = selfId,
            rlvaEnabled = false,
            rlvaAllowsShare = true,
        )
        assertTrue(noImAction is ChatDropAction.Rejected)

        val nonTransferAction = CockpitDropRouter.resolveChatDropAction(
            payload = InventoryDragPayload.fromItem(noTransfer, inv),
            inv = inv,
            isConnected = true,
            activeImRecipient = otherId to "Alice",
            selfId = selfId,
            rlvaEnabled = false,
            rlvaAllowsShare = true,
        )
        assertTrue(nonTransferAction is ChatDropAction.Rejected)

        val rlvaBlockedShare = CockpitDropRouter.resolveChatDropAction(
            payload = InventoryDragPayload.fromItem(transferable, inv),
            inv = inv,
            isConnected = true,
            activeImRecipient = otherId to "Alice",
            selfId = selfId,
            rlvaEnabled = true,
            rlvaAllowsShare = false,
        )
        assertTrue(rlvaBlockedShare is ChatDropAction.Rejected)
        assertEquals(
            CockpitDropRouter.RLVA_SHARE_RESTRICTED_REASON,
            (rlvaBlockedShare as ChatDropAction.Rejected).reason,
        )
    }

    @Test
    fun shareConfirmRlvaGateBlocksOnlyWhenEnabledAndRestricted() {
        // Restriction live at confirm time blocks the send.
        assertTrue(CockpitDropRouter.isShareBlockedByRlva(rlvaEnabled = true, rlvaAllowsShare = false))
        // Enabled but unrestricted sends.
        assertFalse(CockpitDropRouter.isShareBlockedByRlva(rlvaEnabled = true, rlvaAllowsShare = true))
        // Disabled RLVa never blocks, whatever the store would say.
        assertFalse(CockpitDropRouter.isShareBlockedByRlva(rlvaEnabled = false, rlvaAllowsShare = false))
        assertFalse(CockpitDropRouter.isShareBlockedByRlva(rlvaEnabled = false, rlvaAllowsShare = true))
    }

    @Test
    fun executeConfirmedShareReturnsSuccessForNonNullOfferUuid() {
        val offerId = UUID.randomUUID()
        val outcome = CockpitDropRouter.executeConfirmedShare(
            successMessage = "Share Gift Box with Alice",
            shareFailedMessage = "Could not share item.",
        ) { offerId }

        assertEquals("Share Gift Box with Alice", outcome.message)
        assertFalse(outcome.isError)
    }

    @Test
    fun executeConfirmedShareHandlesNullUuidDefensively() {
        val outcome = CockpitDropRouter.executeConfirmedShare(
            successMessage = "Share Gift Box with Alice",
            shareFailedMessage = "Could not share item.",
        ) { Messages.NULL_UUID }

        assertEquals("Could not share item.", outcome.message)
        assertTrue(outcome.isError)
    }

    @Test
    fun executeConfirmedShareCatchesDisconnectIllegalStateException() {
        val outcome = CockpitDropRouter.executeConfirmedShare(
            successMessage = "Share Gift Box with Alice",
            shareFailedMessage = "Could not share item.",
        ) {
            throw IllegalStateException("Not connected to a simulator.")
        }

        assertEquals("Not connected to a simulator.", outcome.message)
        assertTrue(outcome.isError)
    }

    @Test
    fun executeConfirmedShareCatchesIneligibleItemIllegalArgumentException() {
        val outcome = CockpitDropRouter.executeConfirmedShare(
            successMessage = "Share Gift Box with Alice",
            shareFailedMessage = "Could not share item.",
        ) {
            throw IllegalArgumentException("This item is not transferable.")
        }

        assertEquals("This item is not transferable.", outcome.message)
        assertTrue(outcome.isError)
    }

    @Test
    fun executeConfirmedShareFallsBackToShareFailedMessageWhenExceptionMessageIsNullOrBlank() {
        val nullMsgOutcome = CockpitDropRouter.executeConfirmedShare(
            successMessage = "Share Gift Box with Alice",
            shareFailedMessage = "Could not share item.",
        ) {
            throw IllegalStateException()
        }
        assertEquals("Could not share item.", nullMsgOutcome.message)
        assertTrue(nullMsgOutcome.isError)

        val blankMsgOutcome = CockpitDropRouter.executeConfirmedShare(
            successMessage = "Share Gift Box with Alice",
            shareFailedMessage = "Could not share item.",
        ) {
            throw IllegalArgumentException("   ")
        }
        assertEquals("Could not share item.", blankMsgOutcome.message)
        assertTrue(blankMsgOutcome.isError)
    }

    @Test
    fun executeConfirmedShareRethrowsCancellationException() {
        val thrown = assertThrows(CancellationException::class.java) {
            val outcome = CockpitDropRouter.executeConfirmedShare(
                successMessage = "Share Gift Box with Alice",
                shareFailedMessage = "Could not share item.",
            ) {
                throw CancellationException("share cancelled")
            }
            assertNotNull(outcome)
        }
        assertEquals("share cancelled", thrown.message)
    }

    @Test
    fun appendSlurlToDraftSeparatesExistingTextCleanly() {
        val slurl = "http://maps.secondlife.com/secondlife/Ahern/128/128/25"
        assertEquals(slurl, CockpitDropRouter.appendSlurlToDraft("", slurl))
        assertEquals("Meet here: $slurl", CockpitDropRouter.appendSlurlToDraft("Meet here:", slurl))
        assertEquals("Meet here: $slurl", CockpitDropRouter.appendSlurlToDraft("Meet here:   ", slurl))
        assertNotNull(CockpitDropRouter.appendSlurlToDraft("Hi", "  "))
        assertFalse(CockpitDropRouter.appendSlurlToDraft("Hi", "").endsWith(" "))
    }

    @Test
    fun resolveActiveChatDraftKeyRoutesBySubViewAndOpenThread() {
        val peer = otherId to "Alice"
        val confId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val groupId = UUID.fromString("44444444-4444-4444-4444-444444444444")

        assertEquals(
            ChatDraftKey.Im(otherId),
            CockpitDropRouter.resolveActiveChatDraftKey("im", peer, null, groupId),
        )
        assertEquals(
            ChatDraftKey.Conference(confId),
            CockpitDropRouter.resolveActiveChatDraftKey("im", peer, confId, groupId),
        )
        assertEquals(
            ChatDraftKey.Local,
            CockpitDropRouter.resolveActiveChatDraftKey("im", null, null, groupId),
        )
        assertEquals(
            ChatDraftKey.Group(groupId),
            CockpitDropRouter.resolveActiveChatDraftKey("group", peer, confId, groupId),
        )
        assertEquals(
            ChatDraftKey.Local,
            CockpitDropRouter.resolveActiveChatDraftKey("group", peer, confId, null),
        )
        assertEquals(
            ChatDraftKey.Local,
            CockpitDropRouter.resolveActiveChatDraftKey("local", peer, confId, groupId),
        )
    }

    @Test
    fun resolveActiveImRecipientForDropScopesToImSubViewWithoutConference() {
        val peer = otherId to "Alice"
        val confId = UUID.fromString("33333333-3333-3333-3333-333333333333")

        assertEquals(
            peer,
            CockpitDropRouter.resolveActiveImRecipientForDrop("im", peer, openConferenceId = null),
        )
        assertNull(
            CockpitDropRouter.resolveActiveImRecipientForDrop("im", peer, openConferenceId = confId),
        )
        assertNull(
            CockpitDropRouter.resolveActiveImRecipientForDrop("local", peer, openConferenceId = null),
        )
        assertNull(
            CockpitDropRouter.resolveActiveImRecipientForDrop("group", peer, openConferenceId = null),
        )
        assertNull(
            CockpitDropRouter.resolveActiveImRecipientForDrop("im", null, openConferenceId = null),
        )
    }

    @Test
    fun toViewportLocalCoordinatesSubtractsRootOrigin() {
        val (localX, localY) = CockpitDropRouter.toViewportLocalCoordinates(
            rootX = 520f,
            rootY = 340f,
            viewportOriginX = 96f,
            viewportOriginY = 64f,
        )
        assertEquals(424f, localX, 0.001f)
        assertEquals(276f, localY, 0.001f)
    }

    @Test
    fun worldDropRezCarriesPrimTerrainOtherAvatarAndSkyCoordinates() {
        val item = testItem(name = "Campfire", assetType = InventoryActionLogic.ASSET_OBJECT)
        val inv = testInventory(item)
        val payload = InventoryDragPayload.fromItem(item, inv)

        // 1. Prim drop populates both targetPosition and rayTargetId.
        val primId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val primPoint = Vec3(142.5f, 118.25f, 26.75f)
        val primHit = testPickHit(localId = 77L, fullId = primId, isAvatar = false).copy(worldPoint = primPoint)
        val primRez = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = primHit,
            hitTargetName = "Deck",
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
            terrainPoint = Vec3(10f, 20f, 21f),
        ) as WorldDropAction.RezObject
        assertEquals(primPoint, primRez.targetPosition)
        assertEquals(primId, primRez.rayTargetId)

        // 2. Terrain drop (hit == null) populates targetPosition from terrainPoint and leaves rayTargetId null.
        val terrainPoint = Vec3(95f, 110f, 22.5f)
        val terrainRez = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = null,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
            terrainPoint = terrainPoint,
        ) as WorldDropAction.RezObject
        assertEquals(terrainPoint, terrainRez.targetPosition)
        assertNull(terrainRez.rayTargetId)

        // 3. Drop on another resident avatar keeps worldPoint but omits rayTargetId.
        val avatarPoint = Vec3(131f, 129f, 25f)
        val otherAvatarHit = testPickHit(localId = 88L, fullId = otherId, isAvatar = true).copy(worldPoint = avatarPoint)
        val avatarRez = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = otherAvatarHit,
            hitTargetName = "Alice",
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        ) as WorldDropAction.RezObject
        assertEquals(avatarPoint, avatarRez.targetPosition)
        assertNull(avatarRez.rayTargetId)

        // 4. Empty sky drop (no prim and no terrain hit) leaves targetPosition and rayTargetId null.
        val skyRez = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = null,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
            terrainPoint = null,
        ) as WorldDropAction.RezObject
        assertNull(skyRez.targetPosition)
        assertNull(skyRez.rayTargetId)
    }

    @Test
    fun resolveOccludedWorldDropTargetDiscardsPickedObjectWhenTerrainIsCloser() {
        val eye = Vec3(100f, 100f, 30f)
        val primId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val undergroundPrimHit = testPickHit(localId = 91L, fullId = primId, isAvatar = false)
            .copy(distance = 15f, worldPoint = Vec3(100f, 100f, 15f))
        val closerTerrain = Vec3(100f, 100f, 22f)

        // Terrain at distance 8m occludes prim at distance 15m -> picked is discarded.
        val (occludedHit, occludedTerrain) = CockpitDropRouter.resolveOccludedWorldDropTarget(
            picked = undergroundPrimHit,
            terrainPoint = closerTerrain,
            eyePosition = eye,
        )
        assertNull(occludedHit)
        assertEquals(closerTerrain, occludedTerrain)

        // Routing the occluded result rezzes at the terrain point without targeting the buried prim.
        val item = testItem(name = "Lantern", assetType = InventoryActionLogic.ASSET_OBJECT)
        val inv = testInventory(item)
        val rezAction = CockpitDropRouter.resolveWorldDropAction(
            payload = InventoryDragPayload.fromItem(item, inv),
            inv = inv,
            isConnected = true,
            hit = occludedHit,
            hitTargetName = null,
            hitInspectInfo = null,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
            terrainPoint = occludedTerrain,
        ) as WorldDropAction.RezObject
        assertEquals(closerTerrain, rezAction.targetPosition)
        assertNull(rezAction.rayTargetId)

        // Prim closer than terrain (5m vs 8m) -> picked object is preserved.
        val aboveGroundPrimHit = undergroundPrimHit.copy(distance = 5f, worldPoint = Vec3(100f, 100f, 25f))
        val (visibleHit, visibleTerrain) = CockpitDropRouter.resolveOccludedWorldDropTarget(
            picked = aboveGroundPrimHit,
            terrainPoint = closerTerrain,
            eyePosition = eye,
        )
        assertEquals(aboveGroundPrimHit, visibleHit)
        assertEquals(closerTerrain, visibleTerrain)

        // Equal distance tie favors the picked object (matching SharedViewportPickCoordinator).
        val flushPrimHit = undergroundPrimHit.copy(distance = 8f, worldPoint = closerTerrain)
        val (tieHit, tieTerrain) = CockpitDropRouter.resolveOccludedWorldDropTarget(
            picked = flushPrimHit,
            terrainPoint = closerTerrain,
            eyePosition = eye,
        )
        assertEquals(flushPrimHit, tieHit)
        assertEquals(closerTerrain, tieTerrain)
    }

    @Test
    fun awaitObjectPropertiesForDropReturnsCachedValueImmediatelyWithoutRequesting() = runTest {
        val targetId = UUID.randomUUID()
        val cachedProps = ObjectPropertiesInfo(
            objectId = targetId,
            ownerId = selfId,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY,
            name = "Wall",
        )
        val flow = MutableStateFlow(mapOf(targetId to cachedProps))
        var requestCount = 0

        val result = CockpitDropRouter.awaitObjectPropertiesForDrop(
            targetId = targetId,
            objectProperties = flow,
            requestProperties = { requestCount++ },
            timeoutMs = 1_000L,
        )

        assertEquals(cachedProps, result)
        assertEquals(0, requestCount)
    }

    @Test
    fun awaitObjectPropertiesForDropAwaitsAsyncEmissionAndRoutesToApplyTexture() = runTest {
        val texAssetId = UUID.randomUUID()
        val item = testItem(name = "Brick", assetType = InventoryActionLogic.ASSET_TEXTURE, assetId = texAssetId)
        val inv = testInventory(item)
        val payload = InventoryDragPayload.fromItem(item, inv)
        val primHit = testPickHit(localId = 108L, faceIndex = 1, isAvatar = false)
        val targetId = primHit.fullId!!
        val expectedProps = ObjectPropertiesInfo(
            objectId = targetId,
            ownerId = selfId,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY,
            name = "Brick Wall",
        )
        val flow = MutableStateFlow<Map<UUID, ObjectPropertiesInfo>>(emptyMap())
        var requestCount = 0

        val emitter = launch {
            delay(150L)
            flow.value = mapOf(targetId to expectedProps)
        }

        val awaited = CockpitDropRouter.awaitObjectPropertiesForDrop(
            targetId = targetId,
            objectProperties = flow,
            requestProperties = { requestCount++ },
            timeoutMs = 1_000L,
        )
        emitter.join()

        assertEquals(1, requestCount)
        assertEquals(expectedProps, awaited)

        val action = CockpitDropRouter.resolveWorldDropAction(
            payload = payload,
            inv = inv,
            isConnected = true,
            hit = primHit,
            hitTargetName = awaited?.name,
            hitInspectInfo = awaited,
            selfId = selfId,
            activeGroupId = null,
            rlvaEnabled = false,
        )
        assertTrue(action is WorldDropAction.ApplyTexture)
        val applyTex = action as WorldDropAction.ApplyTexture
        assertEquals(texAssetId, applyTex.textureAssetId)
        assertEquals(108L, applyTex.targetLocalId)
        assertEquals(1, applyTex.faceIndex)
        assertEquals(UiText.DynamicString("Brick Wall"), applyTex.targetName)
    }

    @Test
    fun awaitObjectPropertiesForDropReturnsNullOnTimeout() = runTest {
        val targetId = UUID.randomUUID()
        val unrelatedId = UUID.randomUUID()
        val flow = MutableStateFlow<Map<UUID, ObjectPropertiesInfo>>(emptyMap())
        var requestCount = 0

        val emitter = launch {
            delay(100L)
            flow.value = mapOf(
                unrelatedId to ObjectPropertiesInfo(
                    objectId = unrelatedId,
                    ownerId = selfId,
                    ownerMask = ObjectPermissionsLogic.PERM_MODIFY,
                ),
            )
        }

        val awaited = CockpitDropRouter.awaitObjectPropertiesForDrop(
            targetId = targetId,
            objectProperties = flow,
            requestProperties = { requestCount++ },
            timeoutMs = 500L,
        )
        emitter.join()

        assertEquals(1, requestCount)
        assertNull(awaited)
    }
}
