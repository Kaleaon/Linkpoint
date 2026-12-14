package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSelection
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class RlvaSharedFolderAndVisionTest {

    private fun buildSampleSharedInventory(): Triple<InventoryState, Map<String, UUID>, Map<String, UUID>> {
        val rootId = UUID(0, 1)
        val rlvRootId = UUID(0, 2)
        val outfitsId = UUID(0, 3)
        val formalId = UUID(0, 4)
        val casualId = UUID(0, 5)
        val dotHiddenId = UUID(0, 6)
        val insideDotId = UUID(0, 7)
        val emptyDirId = UUID(0, 8)

        val shirtItemId = UUID(1, 1)
        val jacketItemId = UUID(1, 2)
        val cuffAttachmentId = UUID(1, 3)
        val shoesItemId = UUID(1, 4)
        val hiddenCollarId = UUID(1, 5)
        val notecardId = UUID(1, 6)

        val folders = mapOf(
            rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", typeDefault = 8, version = 1),
            rlvRootId to InventoryFolder(rlvRootId, rootId, "#RLV", typeDefault = -1, version = 1),
            outfitsId to InventoryFolder(outfitsId, rlvRootId, "Outfits", typeDefault = -1, version = 1),
            formalId to InventoryFolder(formalId, outfitsId, "Formal", typeDefault = -1, version = 1),
            casualId to InventoryFolder(casualId, outfitsId, "Casual", typeDefault = -1, version = 1),
            dotHiddenId to InventoryFolder(dotHiddenId, rlvRootId, ".Private", typeDefault = -1, version = 1),
            insideDotId to InventoryFolder(insideDotId, dotHiddenId, "SecretFormal", typeDefault = -1, version = 1),
            emptyDirId to InventoryFolder(emptyDirId, rlvRootId, "Empty", typeDefault = -1, version = 1),
        )
        val items = mapOf(
            formalId to listOf(
                InventoryItem(shirtItemId, formalId, "Silk Shirt", assetType = 5, invType = 18, description = "", assetId = UUID(2, 1), flags = 4),
                InventoryItem(jacketItemId, formalId, "Velvet Jacket", assetType = 5, invType = 18, description = "", assetId = UUID(2, 2), flags = 8),
                InventoryItem(notecardId, formalId, "Readme", assetType = 7, invType = 7, description = "", assetId = UUID(2, 3)),
            ),
            casualId to listOf(
                InventoryItem(cuffAttachmentId, casualId, "Wrist Cuff", assetType = 6, invType = 6, description = "", assetId = UUID(2, 4)),
                InventoryItem(shoesItemId, casualId, "Boots", assetType = 5, invType = 18, description = "", assetId = UUID(2, 5), flags = 6),
            ),
            dotHiddenId to listOf(
                InventoryItem(hiddenCollarId, dotHiddenId, "Hidden Collar", assetType = 6, invType = 6, description = "", assetId = UUID(2, 6)),
            ),
        )
        val state = InventoryState(rootId = rootId, folders = folders, items = items, loaded = folders.keys)
        val folderMap = mapOf(
            "root" to rootId,
            "rlv" to rlvRootId,
            "outfits" to outfitsId,
            "formal" to formalId,
            "casual" to casualId,
            "dot" to dotHiddenId,
            "empty" to emptyDirId,
        )
        val itemMap = mapOf(
            "shirt" to shirtItemId,
            "jacket" to jacketItemId,
            "cuff" to cuffAttachmentId,
            "shoes" to shoesItemId,
            "hidden" to hiddenCollarId,
        )
        return Triple(state, folderMap, itemMap)
    }

    @Test
    fun `shared folder lookup excludes dot folders and computes accurate getinvworn bitmasks`() {
        val (inv, _, items) = buildSampleSharedInventory()
        val rlva = RlvaEngine(enabled = true)

        // Path resolution works case-insensitively and ignores dot-folders.
        assertNotNull(rlva.resolveSharedFolder(inv, ""))
        assertEquals("Formal", rlva.resolveSharedFolder(inv, "outfits/formal")?.name)
        assertNull(rlva.resolveSharedFolder(inv, ".Private"))
        assertNull(rlva.resolveSharedFolder(inv, ".Private/SecretFormal"))

        // @getinv excludes .Private and lists visible subfolders alphabetically.
        assertEquals("Empty,Outfits", rlva.querySharedFolderReply(inv, "", includeWornState = false, wornItemIds = emptySet()))
        assertEquals("Casual,Formal", rlva.querySharedFolderReply(inv, "Outfits", includeWornState = false, wornItemIds = emptySet()))

        // @getinvworn bitmasks:
        // None worn: Formal has 2 direct wearables (notecard ignored) -> 10, Casual -> 10, Outfits has 0 direct + unworn descendants -> 01.
        assertEquals(
            "|01,Empty|00,Outfits|01",
            rlva.querySharedFolderReply(inv, "", includeWornState = true, wornItemIds = emptySet()),
        )

        // Partial worn: 1 of 2 items in Formal worn -> Formal=20, Casual=10, Outfits=02.
        assertEquals(
            "|02,Casual|10,Formal|20",
            rlva.querySharedFolderReply(inv, "Outfits", includeWornState = true, wornItemIds = setOf(items.getValue("shirt"))),
        )

        // All Formal worn, none Casual worn -> Formal=30, Casual=10, Outfits=02.
        assertEquals(
            "|02,Casual|10,Formal|30",
            rlva.querySharedFolderReply(
                inv,
                "Outfits",
                includeWornState = true,
                wornItemIds = setOf(items.getValue("shirt"), items.getValue("jacket")),
            ),
        )

        // All items across Formal and Casual worn -> Formal=30, Casual=30, Outfits=03, #RLV=03.
        val allWorn = setOf(items.getValue("shirt"), items.getValue("jacket"), items.getValue("cuff"), items.getValue("shoes"))
        assertEquals(
            "|03,Empty|00,Outfits|03",
            rlva.querySharedFolderReply(inv, "", includeWornState = true, wornItemIds = allWorn),
        )

        // @findfolder supports && criteria and ignores .Private/SecretFormal.
        assertEquals("Outfits/Formal", rlva.findSharedFolderPath(inv, "outfits&&form"))
        assertEquals("", rlva.findSharedFolderPath(inv, "secret"))
    }

    @Test
    fun `folder attach and detach commands parse effects and enforce folder lock states`() {
        val rlva = RlvaEngine(enabled = true)
        val collarId = UUID.randomUUID()

        val effects = rlva.processCommand(
            collarId,
            "Collar",
            "@findfolder:outfits&&formal=77,attach:Outfits/Formal=force,attachover:Outfits/Casual=force,detach:Outfits/Formal=force",
        )
        assertEquals(RlvaEffect.FindSharedFolder(77, "outfits&&formal"), effects[0])
        assertEquals(RlvaEffect.AttachSharedFolder("Outfits/Formal", recursive = false, replaceExisting = true), effects[1])
        assertEquals(RlvaEffect.AttachSharedFolder("Outfits/Casual", recursive = false, replaceExisting = false), effects[2])
        assertEquals(RlvaEffect.DetachSharedFolder("Outfits/Formal", recursive = false), effects[3])

        // Folder locks propagate from parent folder to nested subfolders.
        assertTrue(rlva.canDetachSharedFolder("Outfits/Formal"))
        assertTrue(rlva.canAttachSharedFolder("Outfits/Formal"))

        rlva.processCommand(collarId, "Collar", "@detach:Outfits=n,attach:Outfits/Casual=n")
        assertFalse(rlva.canDetachSharedFolder("Outfits"))
        assertFalse(rlva.canDetachSharedFolder("Outfits/Formal"))
        assertTrue(rlva.isFolderLocked("Outfits/Formal"))
        assertFalse(rlva.canAttachSharedFolder("Outfits/Casual"))
        assertTrue(rlva.canAttachSharedFolder("Outfits/Formal"))

        // Clearing unlocks immediately.
        rlva.processCommand(collarId, "Collar", "@detach:Outfits=y,attach:Outfits/Casual=y")
        assertTrue(rlva.canDetachSharedFolder("Outfits/Formal"))
        assertTrue(rlva.canAttachSharedFolder("Outfits/Casual"))
        assertFalse(rlva.isFolderLocked("Outfits/Formal"))
    }

    @Test
    fun `ui gates tplure exceptions fartouch camera limits setenv and setsphere work and stay opt-in`() {
        val rlva = RlvaEngine(enabled = false)
        val collarId = UUID.randomUUID()
        val trustedFriend = UUID.randomUUID()
        val stranger = UUID.randomUUID()

        // Strictly opt-in when disabled: commands are ignored and all gates allow access.
        rlva.processCommand(collarId, "Collar", "@showinv=n,showworldmap=n,tplure=n,fartouch:1.5=n,setenv=n,setsphere=n")
        assertTrue(rlva.canOpenInventory())
        assertTrue(rlva.canOpenWorldMap())
        assertTrue(rlva.canAcceptTeleportLure(stranger))
        assertNull(rlva.maxTouchDistanceMeters())
        assertTrue(rlva.canSetEnvironment())
        assertFalse(rlva.visionSphereState().active)

        // Enable RLVa and apply restrictions + per-UUID lure exception.
        rlva.enabled = true
        rlva.processCommand(
            collarId,
            "Collar",
            "@showinv=n,showworldmap=n,tplure=n,tplure:$trustedFriend=add,fartouch:1.5=n,camdistmin:2.0=n,camdistmax:5.0=n,setenv=n,setsphere=n,setsphere_distmin:1.0=force,setsphere_distmax:5.0=force,setsphere_valuemin:0.1=force,setsphere_valuemax:0.8=force,setsphere_tint:0.2/0.0/0.4=force",
        )
        assertFalse(rlva.canOpenInventory())
        assertFalse(rlva.canOpenWorldMap())
        assertFalse(rlva.canAcceptTeleportLure(stranger))
        assertTrue(rlva.canAcceptTeleportLure(trustedFriend))
        assertEquals(1.5f, rlva.maxTouchDistanceMeters() ?: -1f, 1e-3f)
        assertEquals(2.0f, rlva.minCameraDistanceMeters() ?: -1f, 1e-3f)
        assertEquals(5.0f, rlva.maxCameraDistanceMeters() ?: -1f, 1e-3f)
        assertFalse(rlva.canSetEnvironment())

        // CameraRig clamps orbit distance within [@camdistmin, @camdistmax].
        val rig = CameraRig()
        rig.applyDistanceLimits(rlva.minCameraDistanceMeters(), rlva.maxCameraDistanceMeters())
        assertEquals(5.0f, rig.distance, 1e-3f)
        rig.zoom(10f)
        assertEquals(5.0f, rig.distance, 1e-3f)
        rig.zoom(-10f)
        assertEquals(2.0f, rig.distance, 1e-3f)
        rig.snapToPreset(CameraSnapPreset.OVERHEAD, avatarYaw = 0f)
        assertEquals(5.0f, rig.distance, 1e-3f)

        // Vision sphere state computes distance-based vignette alpha.
        val sphere = rlva.visionSphereState()
        assertTrue(sphere.active)
        assertEquals(0.2f, sphere.tintRed, 1e-3f)
        assertEquals(0.4f, sphere.tintBlue, 1e-3f)
        assertEquals(0.1f, sphere.computeOverlayAlpha(1.0f), 1e-3f)
        assertEquals(0.45f, sphere.computeOverlayAlpha(3.0f), 1e-3f)
        assertEquals(0.8f, sphere.computeOverlayAlpha(5.0f), 1e-3f)

        // Clearing restores normal UI access, camera distance bounds, and unobstructed viewport.
        rlva.clearAll()
        assertTrue(rlva.canOpenInventory())
        assertTrue(rlva.canOpenWorldMap())
        assertTrue(rlva.canAcceptTeleportLure(stranger))
        assertNull(rlva.maxTouchDistanceMeters())
        assertNull(rlva.minCameraDistanceMeters())
        assertNull(rlva.maxCameraDistanceMeters())
        assertTrue(rlva.canSetEnvironment())
        assertFalse(rlva.visionSphereState().active)
        assertEquals(0f, rlva.visionSphereState().computeOverlayAlpha(5.0f), 1e-3f)

        rig.applyDistanceLimits(rlva.minCameraDistanceMeters(), rlva.maxCameraDistanceMeters())
        rig.snapToPreset(CameraSnapPreset.OVERHEAD, avatarYaw = 0f)
        assertEquals(CameraSnapPreset.OVERHEAD.distanceMeters, rig.distance, 1e-3f)
    }

    @Test
    fun `viewer session enforces fartouch tplure teleportHome and setenv gates end to end`(): Unit = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlva-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Wait for agent position so distance calculation has avatar coordinates.
                val pos = session.agentPosition.awaitStateValue(timeoutMs = 5_000L, what = "agent position") { it }
                val ownPos = floatArrayOf(pos.x, pos.y, pos.z)

                val collarId = UUID.randomUUID()
                val exemptSender = UUID.randomUUID()
                val blockedSender = UUID.randomUUID()

                session.setRlvaEnabled(true)
                session.rlva.processCommand(
                    collarId,
                    "Collar",
                    "@fartouch:1.5=n,tplure=n,tplure:$exemptSender=add,tploc=n,setenv=n,setsphere=n",
                )
                // Sync flows via setRlvaEnabled(true)
                session.setRlvaEnabled(true)
                assertTrue(session.rlvaVisionSphere.value.active)

                // 1. Touch beyond 1.5m is refused; touch within 1.0m succeeds.
                val farPos = Vec3(ownPos[0] + 5.0f, ownPos[1], ownPos[2])
                val nearPos = Vec3(ownPos[0] + 1.0f, ownPos[1], ownPos[2])
                assertFalse(session.touchObject(2L, 0, farPos, Vec3.ZERO, Vec3.ZERO))
                assertTrue(session.touchObject(2L, 0, nearPos, Vec3.ZERO, Vec3.ZERO))

                // 2. Non-exempt teleport lure is blocked (no TeleportLureRequest sent).
                val luresBefore = grid.lureAccepted.size
                val blockedLureId = UUID.randomUUID()
                session.acceptOffer(PendingOffer.Lure(id = blockedLureId, fromName = "Stranger", text = "Come here", fromAgentId = blockedSender))
                delay(50)
                assertEquals(luresBefore, grid.lureAccepted.size)

                // Exempt sender's lure IS allowed.
                val exemptLureId = UUID.randomUUID()
                session.acceptOffer(PendingOffer.Lure(id = exemptLureId, fromName = "Trusted", text = "Come here", fromAgentId = exemptSender))
                grid.awaitCondition(timeoutMs = 3_000L, what = "exempt lure accepted") {
                    exemptLureId in it.lureAccepted
                }

                // 3. teleportHome is blocked by @tploc=n.
                val homeBefore = grid.packetsReceived.count { it == Msg.TeleportLandmarkRequest }
                session.teleportHome()
                delay(50)
                assertEquals(homeBefore, grid.packetsReceived.count { it == Msg.TeleportLandmarkRequest })

                // 4. setFixedEnvironment is blocked by @setenv=n.
                session.setFixedEnvironment(Env.DEFAULT_SKY, Env.DEFAULT_WATER)
                assertEquals(EnvironmentSelection.REGION, session.environmentSelection.value)

                // 5. Clearing restrictions restores environment edits, far touch, and clears vision sphere.
                session.clearRlvaRestrictions()
                assertFalse(session.rlvaVisionSphere.value.active)
                assertTrue(session.touchObject(2L, 0, farPos, Vec3.ZERO, Vec3.ZERO))
                session.setFixedEnvironment(Env.DEFAULT_SKY, Env.DEFAULT_WATER)
                assertEquals(EnvironmentSelection.LOCAL, session.environmentSelection.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `viewer session hydrates unloaded RLV folders and COF on demand and syncs attach detach under global detach lock`(): Unit = runBlocking {
        val cofId = UUID(0, 46)
        val rlvRootId = UUID(0, 50)
        val outfitsId = UUID(0, 51)
        val formalId = UUID(0, 52)
        val casualId = UUID(0, 53)
        val dotHiddenId = UUID(0, 54)

        val shirtId = UUID(10, 1)
        val cuffId = UUID(10, 2)
        val preWornLinkId = UUID(10, 90)
        val preWornCuffId = UUID(10, 3)
        val hiddenCollarId = UUID(10, 4)

        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(formalId, outfitsId, "Formal", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(casualId, outfitsId, "Casual", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(dotHiddenId, rlvRootId, ".Private", typeDefault = -1),
            )
            extraFolderItems[formalId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shirtId,
                    parentId = formalId,
                    name = "Silk Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = UUID(20, 1),
                    flags = 4, // SHIRT
                ),
            )
            extraFolderItems[casualId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = cuffId,
                    parentId = casualId,
                    name = "Wrist Cuff",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID(20, 2),
                ),
                MockGrid.MockInventoryItemSpec(
                    id = preWornCuffId,
                    parentId = casualId,
                    name = "Ankle Cuff",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID(20, 3),
                ),
            )
            extraFolderItems[dotHiddenId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = hiddenCollarId,
                    parentId = dotHiddenId,
                    name = "Hidden Collar",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID(20, 4),
                ),
            )
            // Current Outfit Folder starts with a link to preWornCuffId so @getinvworn sees a non-zero mask on fresh login.
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = preWornLinkId,
                    parentId = cofId,
                    name = "Ankle Cuff",
                    assetType = 24, // AT_LINK
                    invType = 6,
                    assetId = preWornCuffId,
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-hydrate-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                // Verify folders and COF are NOT preloaded at login.
                assertTrue(session.inventory.value.loaded.isEmpty())
                assertTrue(grid.inventoryFolderRequests.isEmpty())

                session.setRlvaEnabled(true)
                val relayId = UUID.randomUUID()

                suspend fun awaitChannelReply(channel: Int, minCount: Int = 1): String = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel $channel") { g ->
                    val matches = g.chatMessagesWithChannel.filter { it.first == channel }
                    if (matches.size >= minCount) matches.last().second else null
                }

                // 1. @getinvworn on unloaded #RLV/Outfits hydrates Outfits, Formal, Casual, and COF, skipping .Private.
                grid.sendOwnerSay(relayId, "Relay", "@getinvworn:Outfits=101")
                val initialWornReply = awaitChannelReply(101)
                assertEquals("|02,Casual|20,Formal|10", initialWornReply)
                assertTrue(outfitsId in session.inventory.value.loaded)
                assertTrue(formalId in session.inventory.value.loaded)
                assertTrue(casualId in session.inventory.value.loaded)
                assertTrue(cofId in session.inventory.value.loaded)
                assertFalse("Dot-folder must never be fetched", dotHiddenId in grid.inventoryFolderRequests)

                // 2. Subsequent @getinvworn must NOT re-fetch already loaded folders.
                val fetchesBeforeSecondQuery = grid.inventoryFolderRequests.size
                grid.sendOwnerSay(relayId, "Relay", "@getinvworn:Outfits=102")
                assertEquals("|02,Casual|20,Formal|10", awaitChannelReply(102))
                assertEquals(fetchesBeforeSecondQuery, grid.inventoryFolderRequests.size)

                // 3. Serialized @attach + @getinvworn in arrival order equips wearable & attachment and updates COF links.
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Formal=force,attach:Outfits/Casual=force,getinvworn:Outfits=103")
                assertEquals("|03,Casual|30,Formal|30", awaitChannelReply(103))
                val wornAfterAttach = session.wornItemIdsSnapshot()
                assertTrue(shirtId in wornAfterAttach)
                assertTrue(cuffId in wornAfterAttach)
                assertTrue(preWornCuffId in wornAfterAttach)
                val cofLinksAfterAttach = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertTrue(shirtId in cofLinksAfterAttach)
                assertTrue(cuffId in cofLinksAfterAttach)
                assertTrue(Msg.RezSingleAttachmentFromInv in grid.packetsReceived)

                // 4. Global @detach=n must NOT block scripted @detach:Outfits/Casual=force when folder is unlocked.
                grid.sendOwnerSay(relayId, "Relay", "@detach=n")
                delay(50)
                assertFalse("Manual detach must still be blocked by global @detach=n", session.detachInventoryItem(cuffId))

                val detachesBefore = grid.packetsReceived.count { it == Msg.DetachAttachmentIntoInv }
                grid.sendOwnerSay(relayId, "Relay", "@detach:Outfits/Casual=force,getinvworn:Outfits=104")
                assertEquals("|02,Casual|10,Formal|30", awaitChannelReply(104))
                assertTrue(grid.packetsReceived.count { it == Msg.DetachAttachmentIntoInv } > detachesBefore)
                val wornAfterDetach = session.wornItemIdsSnapshot()
                assertFalse(cuffId in wornAfterDetach)
                assertFalse(preWornCuffId in wornAfterDetach)
                val cofLinksAfterDetach = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertFalse(cuffId in cofLinksAfterDetach)
                assertFalse(preWornCuffId in cofLinksAfterDetach)

                // 5. Folder-level @detach:Outfits/Casual=n and @sharedunwear=n MUST block scripted folder detach.
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Casual=force,detach:Outfits/Casual=n,detach:Outfits/Casual=force,getinvworn:Outfits=105")
                assertEquals("|03,Casual|30,Formal|30", awaitChannelReply(105))
                assertTrue(cuffId in session.wornItemIdsSnapshot())

                grid.sendOwnerSay(relayId, "Relay", "@detach:Outfits/Casual=y,sharedunwear=n,detach:Outfits/Casual=force,getinvworn:Outfits=106")
                assertEquals("|03,Casual|30,Formal|30", awaitChannelReply(106))
                assertTrue(cuffId in session.wornItemIdsSnapshot())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `viewer session fails safely and replies best-effort when FetchInventoryDescendents2 fails`(): Unit = runBlocking {
        val rlvRootId = UUID(0, 60)
        val outfitsId = UUID(0, 61)

        val grid = MockGrid().apply {
            failInventoryFetch = true
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-fail-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.udpFolderFetchTimeoutMs = 200L
                session.connect(login)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@getinvworn:=201")

                val reply = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 201") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 201 }?.second
                }
                assertEquals("|00,Outfits|00", reply)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `dropped UDP LinkInventoryItem replies do not stall RLVa getinvworn after shared attach`(): Unit = runBlocking {
        val cofId = UUID(0, 76)
        val rlvRootId = UUID(0, 80)
        val outfitsId = UUID(0, 81)
        val formalId = UUID(0, 82)
        val casualId = UUID(0, 83)

        val shirtId = UUID(12, 1)
        val cuffId = UUID(12, 2)

        val grid = MockGrid().apply {
            replyToLinkInventoryItem = false
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(formalId, outfitsId, "Formal", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(casualId, outfitsId, "Casual", typeDefault = -1),
            )
            extraFolderItems[formalId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shirtId,
                    parentId = formalId,
                    name = "Silk Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = UUID(22, 1),
                    flags = 4,
                ),
            )
            extraFolderItems[casualId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = cuffId,
                    parentId = casualId,
                    name = "Wrist Cuff",
                    assetType = 6,
                    invType = 6,
                    assetId = UUID(22, 2),
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-drop-link-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Formal=force,attach:Outfits/Casual=force,getinvworn:Outfits=107")

                val reply = grid.awaitState(timeoutMs = 4_000L, what = "reply on channel 107") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 107 }?.second
                }
                assertEquals("|03,Casual|30,Formal|30", reply)
                val worn = session.wornItemIdsSnapshot()
                assertTrue(shirtId in worn)
                assertTrue(cuffId in worn)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
