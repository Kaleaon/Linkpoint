package app.linkpoint.core

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class RlvaWornOutfitPipelineTest {

    @Test
    fun `RlvaEngine routes worn-outfit commands preserves folder routing and enforces opt-in and channel validation`() {
        val objectId = UUID.randomUUID()

        // Strictly opt-in when disabled: zero effects and zero restrictions.
        val disabled = RlvaEngine(enabled = false)
        assertTrue(
            disabled.processCommand(
                objectId,
                "Collar",
                "@detach=force,detach:chest=force,remattach:neck=force,remoutfit:shirt=force,detachme=force,getattach=1234,getoutfit=1235",
            ).isEmpty(),
        )
        assertEquals(0, disabled.activeCount)

        val rlva = RlvaEngine(enabled = true)

        // Bare @detach=force and point-targeted @detach:<point>=force route to ForceDetachAttachments;
        // non-point paths route to DetachSharedFolder, and @detachall always routes to DetachSharedFolder(recursive=true).
        val detachEffects = rlva.processCommand(
            objectId,
            "Collar",
            "@detach=force,detach:Chest=force,detach:Right Hand=force,detach:r forearm=force,detach:Top Right=force,detach:Outfits/Formal=force,detachall:Outfits=force,detachall=force",
        )
        assertEquals(
            listOf(
                RlvaEffect.ForceDetachAttachments(pointName = ""),
                RlvaEffect.ForceDetachAttachments(pointName = "chest"),
                RlvaEffect.ForceDetachAttachments(pointName = "right hand"),
                RlvaEffect.ForceDetachAttachments(pointName = "right forearm"),
                RlvaEffect.ForceDetachAttachments(pointName = "hud top right"),
                RlvaEffect.DetachSharedFolder(subPath = "Outfits/Formal", recursive = false),
                RlvaEffect.DetachSharedFolder(subPath = "Outfits", recursive = true),
                RlvaEffect.DetachSharedFolder(subPath = "", recursive = true),
            ),
            detachEffects,
        )

        // @remattach, @remoutfit, @detachme, @getattach, @getoutfit parsing.
        val outfitEffects = rlva.processCommand(
            objectId,
            "HUD",
            "@remattach=force,remattach:Neck=force,remattach:UnknownPoint=force,remoutfit=force,remoutfit:Shirt=force,remoutfit:InvalidLayer=force,detachme=force,detachme=n,getattach=1234,getattach:Right Hand=1235,getoutfit=1236,getoutfit:Tattoo=1237",
        )
        assertEquals(
            listOf(
                RlvaEffect.ForceDetachAttachments(pointName = ""),
                RlvaEffect.ForceDetachAttachments(pointName = "neck"),
                RlvaEffect.ForceRemoveOutfit(layerName = ""),
                RlvaEffect.ForceRemoveOutfit(layerName = "shirt"),
                RlvaEffect.ForceDetachSelf(objectId = objectId),
                RlvaEffect.QueryAttachments(channel = 1234, pointName = ""),
                RlvaEffect.QueryAttachments(channel = 1235, pointName = "right hand"),
                RlvaEffect.QueryOutfit(channel = 1236, layerName = ""),
                RlvaEffect.QueryOutfit(channel = 1237, layerName = "tattoo"),
            ),
            outfitEffects,
        )

        // Positive-channel validation: channel 0, negative, or non-integer must be ignored.
        assertTrue(
            rlva.processCommand(
                objectId,
                "HUD",
                "@getattach=0,getattach=-5,getattach=abc,getoutfit=0,getoutfit=-1,getoutfit=force",
            ).isEmpty(),
        )

        // Non-force params on detach, detachall, remattach, and remoutfit still register restrictions.
        assertTrue(
            rlva.processCommand(
                objectId,
                "Collar",
                "@detach=n,remattach:chest=n,remoutfit:shirt=n",
            ).isEmpty(),
        )
        assertTrue(rlva.isObjectDetachLocked(objectId))
        assertFalse(rlva.canDetachPoint("chest"))
        assertFalse(rlva.canRemoveOutfit("shirt"))
        assertTrue(rlva.canRemoveOutfit("pants"))
    }

    @Test
    fun `formatGetAttachReply and formatGetOutfitReply emit canonical RLVa bitmasks`() {
        val attachMask = RlvaEngine.formatGetAttachReply(setOf(1, 6, 35, 39, 55))
        assertEquals(56, attachMask.length)
        assertEquals('0', attachMask[0])
        assertEquals('1', attachMask[1]) // Chest
        assertEquals('0', attachMask[2]) // Skull
        assertEquals('1', attachMask[6]) // Right Hand
        assertEquals('1', attachMask[35]) // HUD Center
        assertEquals('1', attachMask[39]) // Neck
        assertEquals('1', attachMask[55]) // Right Hind Foot
        assertEquals("1", RlvaEngine.formatGetAttachReply(setOf(1, 35), "chest"))
        assertEquals("1", RlvaEngine.formatGetAttachReply(setOf(1, 35), "center"))
        assertEquals("1", RlvaEngine.formatGetAttachReply(setOf(1, 35), "hud center"))
        assertEquals("0", RlvaEngine.formatGetAttachReply(setOf(1, 35), "neck"))
        assertEquals("0", RlvaEngine.formatGetAttachReply(setOf(1, 35), "not_a_point"))

        val wornTypes = setOf(
            WearableType.SHIRT,
            WearableType.SKIN,
            WearableType.EYES,
            WearableType.HAIR,
            WearableType.SHAPE,
            WearableType.TATTOO,
            WearableType.UNIVERSAL,
        )
        val outfitMask = RlvaEngine.formatGetOutfitReply(wornTypes)
        assertEquals(RlvaEngine.RLVA_OUTFIT_ORDER.size, outfitMask.length)
        // Order: gloves(0) jacket(1) pants(2) shirt(3) shoes(4) skirt(5) socks(6) underpants(7) undershirt(8)
        //        skin(9) eyes(10) hair(11) shape(12) alpha(13) tattoo(14) physics(15) universal(16)
        assertEquals("00010000011110101", outfitMask)
        assertEquals("1", RlvaEngine.formatGetOutfitReply(wornTypes, "shirt"))
        assertEquals("1", RlvaEngine.formatGetOutfitReply(wornTypes, "universal"))
        assertEquals("0", RlvaEngine.formatGetOutfitReply(wornTypes, "pants"))
        assertEquals("0", RlvaEngine.formatGetOutfitReply(wornTypes, "nonexistent"))
    }

    @Test
    fun `force detach bare and point-targeted respect locks skip HUDs on bare detach and require no RLV folder`(): Unit = runBlocking {
        val cofId = UUID(0, 46)
        val chestItemId = UUID(30, 1)
        val handItemId = UUID(30, 2)
        val neckCollarItemId = UUID(30, 3)
        val spineLockedPtItemId = UUID(30, 4)
        val hudItemId = UUID(30, 5)

        val chestFullId = UUID(40, 1)
        val handFullId = UUID(40, 2)
        val neckCollarFullId = UUID(40, 3)
        val spineFullId = UUID(40, 4)
        val hudFullId = UUID(40, 5)

        val grid = MockGrid().apply {
            extraSkeletonFolders += MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46)
            extraFolderItems[MockGrid.INV_ROOT] = listOf(
                MockGrid.MockInventoryItemSpec(chestItemId, MockGrid.INV_ROOT, "Chest Badge", assetType = 6, invType = 6, assetId = UUID(50, 1)),
                MockGrid.MockInventoryItemSpec(handItemId, MockGrid.INV_ROOT, "Sword", assetType = 6, invType = 6, assetId = UUID(50, 2)),
                MockGrid.MockInventoryItemSpec(neckCollarItemId, MockGrid.INV_ROOT, "Collar", assetType = 6, invType = 6, assetId = UUID(50, 3)),
                MockGrid.MockInventoryItemSpec(spineLockedPtItemId, MockGrid.INV_ROOT, "Backpack", assetType = 6, invType = 6, assetId = UUID(50, 4)),
                MockGrid.MockInventoryItemSpec(hudItemId, MockGrid.INV_ROOT, "HUD", assetType = 6, invType = 6, assetId = UUID(50, 5)),
            )
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(60, 1), cofId, "Chest Badge", assetType = 24, invType = 6, assetId = chestItemId),
                MockGrid.MockInventoryItemSpec(UUID(60, 2), cofId, "Sword", assetType = 24, invType = 6, assetId = handItemId),
                MockGrid.MockInventoryItemSpec(UUID(60, 3), cofId, "Collar", assetType = 24, invType = 6, assetId = neckCollarItemId),
                MockGrid.MockInventoryItemSpec(UUID(60, 4), cofId, "Backpack", assetType = 24, invType = 6, assetId = spineLockedPtItemId),
                MockGrid.MockInventoryItemSpec(UUID(60, 5), cofId, "HUD", assetType = 24, invType = 6, assetId = hudItemId),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val errorNotices = ArrayList<ViewerNotice.Error>()
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-detach-test"),
                )
                val session = createTestViewerSession(http, scope)
                val noticeJob = scope.launch {
                    session.notices.collect { notice ->
                        if (notice is ViewerNotice.Error) errorNotices += notice
                    }
                }
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val selfLocalId = 100L
                val chestLocalId = 201L
                val handLocalId = 202L
                val neckLocalId = 203L
                val spineLocalId = 204L
                val hudLocalId = 205L
                session.scene.putForTest(SimObject(localId = selfLocalId, fullId = session.agentId, pcode = PCode.AVATAR))
                session.scene.putForTest(SimObject(localId = chestLocalId, fullId = chestFullId, parentId = selfLocalId, attachmentPoint = 1, attachItemId = chestItemId))
                session.scene.putForTest(SimObject(localId = handLocalId, fullId = handFullId, parentId = selfLocalId, attachmentPoint = 6, attachItemId = handItemId))
                session.scene.putForTest(SimObject(localId = neckLocalId, fullId = neckCollarFullId, parentId = selfLocalId, attachmentPoint = 39, attachItemId = neckCollarItemId))
                session.scene.putForTest(SimObject(localId = spineLocalId, fullId = spineFullId, parentId = selfLocalId, attachmentPoint = 9, attachItemId = spineLockedPtItemId))
                session.scene.putForTest(SimObject(localId = hudLocalId, fullId = hudFullId, parentId = selfLocalId, attachmentPoint = AttachmentPoint.HUD_TOP_RIGHT, attachItemId = hudItemId))

                suspend fun awaitReply(channel: Int, minCount: Int = 1): String = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel $channel") { g ->
                    val matches = g.chatMessagesWithChannel.filter { it.first == channel }
                    if (matches.size >= minCount) matches.last().second else null
                }

                // Verify initial @getattach full bitmask and single-point queries.
                grid.sendOwnerSay(neckCollarFullId, "Collar", "@getattach=1001,getattach:chest=1002,getattach:right hand=1003,getattach:top right=1004,getattach:skull=1005")
                val initialMask = awaitReply(1001)
                assertEquals(56, initialMask.length)
                assertEquals('1', initialMask[1])
                assertEquals('1', initialMask[6])
                assertEquals('1', initialMask[9])
                assertEquals('1', initialMask[32])
                assertEquals('1', initialMask[39])
                assertEquals('0', initialMask[2])
                assertEquals("1", awaitReply(1002))
                assertEquals("1", awaitReply(1003))
                assertEquals("1", awaitReply(1004))
                assertEquals("0", awaitReply(1005))

                // Lock collar itself (@detach=n) and lock spine point (@remattach:spine=n).
                grid.sendOwnerSay(neckCollarFullId, "Collar", "@detach=n,remattach:spine=n")
                delay(50)

                // Point-targeted @detach:chest=force repeated in compound command + @getattach:chest=1010 (no #RLV folder exists).
                // Must send only ONE ObjectDetach and zero duplicate DetachAttachmentIntoInv packets before KillObject arrives.
                val objectDetachBefore = grid.packetsReceived.count { it == Msg.ObjectDetach }
                val detachIntoInvBefore = grid.packetsReceived.count { it == Msg.DetachAttachmentIntoInv }
                val detachedCountBefore = grid.detachedObjectsReceived.size
                val appearanceBefore = grid.packetsReceived.count { it == Msg.AgentSetAppearance }
                grid.sendOwnerSay(neckCollarFullId, "Collar", "@detach:chest=force,detach:chest=force,getattach:chest=1010")
                assertEquals("0", awaitReply(1010))
                assertEquals(objectDetachBefore + 1, grid.packetsReceived.count { it == Msg.ObjectDetach })
                assertEquals(detachIntoInvBefore, grid.packetsReceived.count { it == Msg.DetachAttachmentIntoInv })
                assertEquals(listOf(chestLocalId), grid.detachedObjectsReceived.drop(detachedCountBefore))
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "single AgentSetAppearance after @detach:chest=force") { g ->
                    g.packetsReceived.count { it == Msg.AgentSetAppearance }.takeIf { it >= appearanceBefore + 1 }
                }
                assertEquals(appearanceBefore + 1, grid.packetsReceived.count { it == Msg.AgentSetAppearance })
                val cofTargetsAfterChest = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertFalse("Chest attachment COF link must be removed", chestItemId in cofTargetsAfterChest)

                // Bare @remattach=force detaches remaining unlocked body attachment (right hand),
                // skips locked collar (@detach=n), locked spine (@remattach:spine=n), and HUD (top right),
                // and emits zero ViewerNotice.Error toasts.
                val objectDetachBeforeBare = grid.packetsReceived.count { it == Msg.ObjectDetach }
                val detachedCountBeforeBare = grid.detachedObjectsReceived.size
                grid.sendOwnerSay(neckCollarFullId, "Collar", "@remattach=force,getattach:right hand=1011,getattach:neck=1012,getattach:spine=1013,getattach:hud top right=1014")
                assertEquals("0", awaitReply(1011))
                assertEquals("1", awaitReply(1012))
                assertEquals("1", awaitReply(1013))
                assertEquals("1", awaitReply(1014))
                assertEquals(objectDetachBeforeBare + 1, grid.packetsReceived.count { it == Msg.ObjectDetach })
                assertEquals(listOf(handLocalId), grid.detachedObjectsReceived.drop(detachedCountBeforeBare))
                assertTrue("Scripted force detach skipping locked items must not emit ViewerNotice.Error", errorNotices.isEmpty())

                // @detachme=force repeated in compound command detaches the self-locked collar once
                // and clears all its restrictions (including @remattach:spine=n).
                val objectDetachBeforeSelf = grid.packetsReceived.count { it == Msg.ObjectDetach }
                val detachIntoInvBeforeSelf = grid.packetsReceived.count { it == Msg.DetachAttachmentIntoInv }
                val detachedCountBeforeSelf = grid.detachedObjectsReceived.size
                grid.sendOwnerSay(neckCollarFullId, "Collar", "@detachme=force,detachme=force,getattach:neck=1015")
                assertEquals("0", awaitReply(1015))
                assertEquals(objectDetachBeforeSelf + 1, grid.packetsReceived.count { it == Msg.ObjectDetach })
                assertEquals(detachIntoInvBeforeSelf, grid.packetsReceived.count { it == Msg.DetachAttachmentIntoInv })
                assertEquals(listOf(neckLocalId), grid.detachedObjectsReceived.drop(detachedCountBeforeSelf))
                assertFalse("Collar self-lock must be cleared after @detachme=force", session.rlva.isObjectDetachLocked(neckCollarFullId))
                assertTrue("Collar @remattach:spine=n must be cleared after @detachme=force", session.rlva.canDetachPoint("spine"))

                // Now that spine is unlocked, @remattach:spine=force detaches it.
                val detachedCountBeforeSpine = grid.detachedObjectsReceived.size
                grid.sendOwnerSay(hudFullId, "HUD", "@remattach:spine=force,getattach:spine=1016")
                assertEquals("0", awaitReply(1016))
                assertEquals(listOf(spineLocalId), grid.detachedObjectsReceived.drop(detachedCountBeforeSpine))

                // Explicitly targeting a HUD point detaches the HUD.
                val detachedCountBeforeHud = grid.detachedObjectsReceived.size
                grid.sendOwnerSay(hudFullId, "HUD", "@detach:hud top right=force,getattach:hud top right=1017")
                assertEquals("0", awaitReply(1017))
                assertEquals(listOf(hudLocalId), grid.detachedObjectsReceived.drop(detachedCountBeforeHud))

                noticeJob.cancel()
                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `remoutfit force and getoutfit strip unlocked layers keep body parts and locked layers and batch sync`(): Unit = runBlocking {
        val cofId = UUID(0, 46)
        val shapeId = UUID(70, 1)
        val skinId = UUID(70, 2)
        val hairId = UUID(70, 3)
        val eyesId = UUID(70, 4)
        val shirtId = UUID(70, 5)
        val pantsId = UUID(70, 6)
        val tattooId = UUID(70, 7)
        val universalId = UUID(70, 8)

        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            extraSkeletonFolders += MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46)
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(80, 1), cofId, "Shape", assetType = 24, invType = 18, assetId = shapeId),
                MockGrid.MockInventoryItemSpec(UUID(80, 2), cofId, "Skin", assetType = 24, invType = 18, assetId = skinId),
                MockGrid.MockInventoryItemSpec(UUID(80, 3), cofId, "Hair", assetType = 24, invType = 18, assetId = hairId),
                MockGrid.MockInventoryItemSpec(UUID(80, 4), cofId, "Eyes", assetType = 24, invType = 18, assetId = eyesId),
                MockGrid.MockInventoryItemSpec(UUID(80, 5), cofId, "Shirt", assetType = 24, invType = 18, assetId = shirtId),
                MockGrid.MockInventoryItemSpec(UUID(80, 6), cofId, "Pants", assetType = 24, invType = 18, assetId = pantsId),
                MockGrid.MockInventoryItemSpec(UUID(80, 7), cofId, "Tattoo", assetType = 24, invType = 18, assetId = tattooId),
                MockGrid.MockInventoryItemSpec(UUID(80, 8), cofId, "Universal", assetType = 24, invType = 18, assetId = universalId),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val errorNotices = ArrayList<ViewerNotice.Error>()
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-outfit-test"),
                )
                val session = createTestViewerSession(http, scope)
                val noticeJob = scope.launch {
                    session.notices.collect { notice ->
                        if (notice is ViewerNotice.Error) errorNotices += notice
                    }
                }
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val hudId = UUID.randomUUID()
                suspend fun awaitReply(channel: Int, minCount: Int = 1): String = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel $channel") { g ->
                    val matches = g.chatMessagesWithChannel.filter { it.first == channel }
                    if (matches.size >= minCount) matches.last().second else null
                }

                // 0. Issue @getoutfit before AgentWearablesUpdate arrives; it must wait for sync
                // rather than replying with an all-zero bitmask.
                val wearablesDeliveryJob = scope.launch {
                    delay(50)
                    grid.sendAgentWearablesUpdate(
                        listOf(
                            WornWearable(WearableType.SHAPE, shapeId, UUID(90, 1), "Shape"),
                            WornWearable(WearableType.SKIN, skinId, UUID(90, 2), "Skin"),
                            WornWearable(WearableType.HAIR, hairId, UUID(90, 3), "Hair"),
                            WornWearable(WearableType.EYES, eyesId, UUID(90, 4), "Eyes"),
                            WornWearable(WearableType.SHIRT, shirtId, UUID(90, 5), "Shirt"),
                            WornWearable(WearableType.PANTS, pantsId, UUID(90, 6), "Pants"),
                            WornWearable(WearableType.TATTOO, tattooId, UUID(90, 7), "Tattoo"),
                            WornWearable(WearableType.UNIVERSAL, universalId, UUID(90, 8), "Universal"),
                        ),
                    )
                }
                grid.sendOwnerSay(hudId, "Dressing HUD", "@getoutfit=2221")
                // pants(2), shirt(3), skin(9), eyes(10), hair(11), shape(12), tattoo(14), universal(16)
                assertEquals("00110000011110101", awaitReply(2221))
                wearablesDeliveryJob.join()
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "initial 8 wearables synced") {
                    session.wornWearables.value.takeIf { it.size == 8 }
                }

                // 1. Compound command @remoutfit:shirt=force,@getoutfit:shirt=2222 executes in FIFO order.
                val wearingBeforeShirt = grid.packetsReceived.count { it == Msg.AgentIsNowWearing }
                val bakeBeforeShirt = grid.packetsReceived.count { it == Msg.AgentCachedTexture }
                grid.sendOwnerSay(hudId, "Dressing HUD", "@remoutfit:shirt=force,getoutfit:shirt=2222")
                assertEquals("0", awaitReply(2222))
                assertFalse(WearableType.SHIRT in session.wornWearables.value)
                assertTrue(WearableType.PANTS in session.wornWearables.value)
                assertEquals(wearingBeforeShirt + 1, grid.packetsReceived.count { it == Msg.AgentIsNowWearing })
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "single appearance bake after @remoutfit:shirt=force") { g ->
                    g.packetsReceived.count { it == Msg.AgentCachedTexture }.takeIf { it >= bakeBeforeShirt + 1 }
                }
                assertEquals(bakeBeforeShirt + 1, grid.packetsReceived.count { it == Msg.AgentCachedTexture })
                val cofTargetsAfterShirt = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertFalse("Shirt COF link must be removed", shirtId in cofTargetsAfterShirt)

                // 2. Lock pants via @remoutfit:pants=n, then run bare @remoutfit=force + @getoutfit=2223.
                // Tattoo & Universal must be removed in ONE batched sync; SHAPE, SKIN, HAIR, EYES, and locked PANTS stay intact.
                val wearingBeforeBare = grid.packetsReceived.count { it == Msg.AgentIsNowWearing }
                val bakeBeforeBare = grid.packetsReceived.count { it == Msg.AgentCachedTexture }
                grid.sendOwnerSay(hudId, "Dressing HUD", "@remoutfit:pants=n,remoutfit=force,getoutfit=2223")
                val maskAfterBare = awaitReply(2223)
                // Only pants(2), skin(9), eyes(10), hair(11), shape(12) remain worn.
                assertEquals("00100000011110000", maskAfterBare)
                assertEquals(
                    setOf(WearableType.SHAPE, WearableType.SKIN, WearableType.HAIR, WearableType.EYES, WearableType.PANTS),
                    session.wornWearables.value.keys,
                )
                assertEquals(wearingBeforeBare + 1, grid.packetsReceived.count { it == Msg.AgentIsNowWearing })
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "single appearance bake after bare @remoutfit=force") { g ->
                    g.packetsReceived.count { it == Msg.AgentCachedTexture }.takeIf { it >= bakeBeforeBare + 1 }
                }
                assertEquals(bakeBeforeBare + 1, grid.packetsReceived.count { it == Msg.AgentCachedTexture })
                val cofTargetsAfterBare = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertFalse("Tattoo COF link must be removed", tattooId in cofTargetsAfterBare)
                assertFalse("Universal COF link must be removed", universalId in cofTargetsAfterBare)
                assertTrue("Locked pants COF link must remain", pantsId in cofTargetsAfterBare)
                assertTrue("Mandatory shape COF link must remain", shapeId in cofTargetsAfterBare)
                assertTrue("Forced undress skipping locked pants must not emit ViewerNotice.Error", errorNotices.isEmpty())

                // 3. Explicit @remoutfit:shape=force must NEVER remove mandatory body parts.
                grid.sendOwnerSay(hudId, "Dressing HUD", "@remoutfit:shape=force,getoutfit:shape=2224")
                assertEquals("1", awaitReply(2224))
                assertTrue(WearableType.SHAPE in session.wornWearables.value)

                noticeJob.cancel()
                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
