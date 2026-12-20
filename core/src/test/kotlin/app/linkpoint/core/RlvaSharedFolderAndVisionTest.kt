package app.linkpoint.core

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSelection
import app.linkpoint.core.inventory.AisLinkRequest
import app.linkpoint.core.inventory.AisOperations
import app.linkpoint.core.inventory.InventoryRepository
import app.linkpoint.core.inventory.UdpInventoryDataSource
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.mock.MockGrid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupParcelInfo
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.model.WearableLayerOrderPlanner
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.CameraSnapPreset
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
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
    fun `run and sit gates support alwaysrun temprun sitground bare sittp numeric sittp min distance and detach release`() {
        val rlva = RlvaEngine(enabled = false)
        val collarId = UUID.randomUUID()
        val cuffId = UUID.randomUUID()

        // Opt-in when disabled: commands are ignored and all run/sit gates allow access.
        rlva.processCommand(collarId, "Collar", "@alwaysrun=n,temprun=n,sitground=n,sittp=n")
        assertTrue(rlva.canAlwaysRun())
        assertTrue(rlva.canTempRun())
        assertTrue(rlva.canSitGround())
        assertNull(rlva.maxSitDistanceMeters())

        // Enable RLVa and apply bare @sittp (1.5 m default) + run/sitground locks.
        rlva.enabled = true
        rlva.processCommand(collarId, "Collar", "@alwaysrun=n,temprun=n,sitground=n,sittp=n")
        assertFalse(rlva.canAlwaysRun())
        assertFalse(rlva.canTempRun())
        assertFalse(rlva.canSitGround())
        assertEquals(1.5f, rlva.maxSitDistanceMeters() ?: -1f, 1e-3f)

        // Second object imposes a stricter numeric @sittp:0.8 -> minimum distance wins.
        rlva.processCommand(cuffId, "Cuff", "@sittp:0.8=n")
        assertEquals(0.8f, rlva.maxSitDistanceMeters() ?: -1f, 1e-3f)

        // A looser rule from the same object does not weaken the stricter limit.
        rlva.processCommand(cuffId, "Cuff", "@sittp:3.5=n")
        assertEquals(0.8f, rlva.maxSitDistanceMeters() ?: -1f, 1e-3f)

        // Detaching the cuff releases @sittp:0.8 and restores collar's 1.5 m bare @sittp limit.
        rlva.releaseObject(cuffId)
        assertEquals(1.5f, rlva.maxSitDistanceMeters() ?: -1f, 1e-3f)
        assertFalse(rlva.canAlwaysRun())
        assertFalse(rlva.canTempRun())
        assertFalse(rlva.canSitGround())

        // Detaching the collar clears all remaining restrictions.
        rlva.releaseObject(collarId)
        assertTrue(rlva.canAlwaysRun())
        assertTrue(rlva.canTempRun())
        assertTrue(rlva.canSitGround())
        assertNull(rlva.maxSitDistanceMeters())

        // Numeric @sittp alone (including 0 m) and negative values ignored.
        rlva.processCommand(collarId, "Collar", "@sittp:-2=n,sittp:2.5=n")
        assertEquals(2.5f, rlva.maxSitDistanceMeters() ?: -1f, 1e-3f)
        rlva.processCommand(cuffId, "Cuff", "@sittp:0=n")
        assertEquals(0f, rlva.maxSitDistanceMeters() ?: -1f, 1e-3f)
        rlva.clearAll()
        assertNull(rlva.maxSitDistanceMeters())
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
                assertTrue(Msg.RezMultipleAttachmentsFromInv in grid.packetsReceived)

                // 4. Global @remattach=n must NOT block scripted @detach:Outfits/Casual=force when folder is unlocked.
                grid.sendOwnerSay(relayId, "Relay", "@remattach=n")
                delay(50)
                assertFalse("Manual detach must still be blocked by global @remattach=n", session.detachInventoryItem(cuffId))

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

    private fun decodeAgentIsNowWearing(body: ByteArray): List<Pair<UUID, Int>> {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        val count = r.u8()
        return List(count) { r.uuid() to r.u8() }
    }

    @Test
    fun `shared attach prefetches AT_LINK targets for linked shape and zero-flag clothing without opening source folders`(): Unit = runBlocking {
        val cofId = UUID(0, 90)
        val bodyPartsId = UUID(0, 91)
        val clothingId = UUID(0, 92)
        val rlvRootId = UUID(0, 93)
        val outfitsId = UUID(0, 94)
        val linkedOutfitId = UUID(0, 95)

        val shapeId = UUID(30, 1)
        val shapeAssetId = UUID(31, 1)
        val shapeLinkId = UUID(32, 1)
        val shirtId = UUID(30, 2)
        val shirtAssetId = UUID(31, 2)
        val shirtLinkId = UUID(32, 2)

        val wornPackets = java.util.concurrent.CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val grid = MockGrid().apply {
            onUdpPacket = { pkt ->
                if (pkt.messageId == Msg.AgentIsNowWearing) {
                    wornPackets += decodeAgentIsNowWearing(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(bodyPartsId, MockGrid.INV_ROOT, "Body Parts", typeDefault = 13),
                MockGrid.MockInventoryFolderSpec(clothingId, MockGrid.INV_ROOT, "Clothing", typeDefault = 5),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(linkedOutfitId, outfitsId, "LinkedOutfit", typeDefault = -1),
            )
            // Real targets live in unloaded Body Parts & Clothing folders.
            extraFolderItems[bodyPartsId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shapeId,
                    parentId = bodyPartsId,
                    name = "Custom Shape",
                    assetType = 13,
                    invType = 18,
                    assetId = shapeAssetId,
                    flags = 0, // SHAPE
                ),
            )
            extraFolderItems[clothingId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shirtId,
                    parentId = clothingId,
                    name = "Zero-Flag Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = shirtAssetId,
                    flags = 4, // SHIRT
                ),
            )
            // #RLV/Outfits/LinkedOutfit contains AT_LINK items with flags == 0 (standard AISv3 link shape).
            extraFolderItems[linkedOutfitId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shapeLinkId,
                    parentId = linkedOutfitId,
                    name = "Custom Shape",
                    assetType = 24,
                    invType = 18,
                    assetId = shapeId,
                    flags = 0,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = shirtLinkId,
                    parentId = linkedOutfitId,
                    name = "Zero-Flag Shirt",
                    assetType = 24,
                    invType = 18,
                    assetId = shirtId,
                    flags = 0,
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-linked-wearable-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/LinkedOutfit=force,getinvworn:Outfits=110")
                val reply = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 110") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 110 }?.second
                }
                assertTrue("Expected LinkedOutfit worn in getinvworn reply: $reply", reply.contains("LinkedOutfit|30"))

                // FetchInventory2 must fetch both target items without opening Body Parts or Clothing folders.
                assertTrue("Shape target must be fetched via FetchInventory2", shapeId in grid.inventoryItemRequests)
                assertTrue("Shirt target must be fetched via FetchInventory2", shirtId in grid.inventoryItemRequests)
                assertFalse("Body Parts folder must remain unopened", bodyPartsId in grid.inventoryFolderRequests)
                assertFalse("Clothing folder must remain unopened", clothingId in grid.inventoryFolderRequests)

                // Worn wearables must hold target item and asset UUIDs, never link UUIDs or NULL_UUID.
                val wornShape = session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()
                val wornShirt = session.wornWearables.value[WearableType.SHIRT]?.singleOrNull()
                assertNotNull("Linked shape must be equipped", wornShape)
                assertNotNull("Zero-flag clothing link must be equipped", wornShirt)
                assertEquals(shapeId, wornShape!!.itemId)
                assertEquals(shapeAssetId, wornShape.assetId)
                assertEquals(shirtId, wornShirt!!.itemId)
                assertEquals(shirtAssetId, wornShirt.assetId)

                // Outbound packet must be AgentIsNowWearing (never AgentWearablesUpdate) with target IDs.
                assertFalse("Client must never send outbound AgentWearablesUpdate", Msg.AgentWearablesUpdate in grid.packetsReceived)
                assertTrue("AgentIsNowWearing must be sent", wornPackets.isNotEmpty())
                val lastWorn = wornPackets.last()
                assertTrue(shapeId to WearableType.SHAPE.code in lastWorn)
                assertTrue(shirtId to WearableType.SHIRT.code in lastWorn)
                assertFalse(lastWorn.any { (id, _) -> id == shapeLinkId || id == shirtLinkId })
                assertFalse(lastWorn.any { (id, code) -> id == Messages.NULL_UUID && (code == WearableType.SHAPE.code || code == WearableType.SHIRT.code) })

                // COF must contain links targeting the resolved items.
                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertTrue(shapeId in cofTargets)
                assertTrue(shirtId in cofTargets)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attach skips broken wearable links without corrupting worn wearables or sending NULL_UUID`(): Unit = runBlocking {
        val cofId = UUID(0, 100)
        val clothingId = UUID(0, 101)
        val rlvRootId = UUID(0, 102)
        val outfitsId = UUID(0, 103)
        val brokenOutfitId = UUID(0, 104)

        val missingShirtId = UUID(35, 1)
        val brokenShirtLinkId = UUID(36, 1)
        val missingShapeId = UUID(35, 2)
        val brokenShapeLinkId = UUID(36, 2)
        val validJacketId = UUID(35, 3)
        val validJacketAssetId = UUID(37, 3)
        val validJacketLinkId = UUID(36, 3)

        val wornPackets = java.util.concurrent.CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val grid = MockGrid().apply {
            onUdpPacket = { pkt ->
                if (pkt.messageId == Msg.AgentIsNowWearing) {
                    wornPackets += decodeAgentIsNowWearing(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(clothingId, MockGrid.INV_ROOT, "Clothing", typeDefault = 5),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(brokenOutfitId, outfitsId, "BrokenOutfit", typeDefault = -1),
            )
            extraFolderItems[clothingId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = validJacketId,
                    parentId = clothingId,
                    name = "Valid Jacket",
                    assetType = 5,
                    invType = 18,
                    assetId = validJacketAssetId,
                    flags = WearableType.JACKET.code,
                ),
            )
            extraFolderItems[brokenOutfitId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = brokenShirtLinkId,
                    parentId = brokenOutfitId,
                    name = "Deleted Shirt",
                    assetType = 24,
                    invType = 18,
                    assetId = missingShirtId,
                    flags = WearableType.SHIRT.code,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = brokenShapeLinkId,
                    parentId = brokenOutfitId,
                    name = "Deleted Shape",
                    assetType = 24,
                    invType = 18,
                    assetId = missingShapeId,
                    flags = 0,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = validJacketLinkId,
                    parentId = brokenOutfitId,
                    name = "Valid Jacket",
                    assetType = 24,
                    invType = 18,
                    assetId = validJacketId,
                    flags = WearableType.JACKET.code,
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-broken-link-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/BrokenOutfit=force,getinvworn:Outfits=111")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 111") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 111 }?.second
                }

                // Valid jacket equips cleanly; broken links are skipped.
                val wornJacket = session.wornWearables.value[WearableType.JACKET]?.singleOrNull()
                assertNotNull("Valid linked jacket must equip", wornJacket)
                assertEquals(validJacketId, wornJacket!!.itemId)
                assertEquals(validJacketAssetId, wornJacket.assetId)
                assertNull("Broken shirt link must not equip", session.wornWearables.value[WearableType.SHIRT])
                assertNull("Broken shape link must not equip", session.wornWearables.value[WearableType.SHAPE])

                val allWorn = session.wornWearables.value.values.flatten()
                assertFalse("No worn wearable may have NULL_UUID assetId", allWorn.any { it.assetId == Messages.NULL_UUID })
                assertFalse("No link UUID may enter wornWearables", allWorn.any { it.itemId == brokenShirtLinkId || it.itemId == brokenShapeLinkId })

                assertTrue("AgentIsNowWearing must be sent for valid jacket", wornPackets.isNotEmpty())
                val lastWorn = wornPackets.last()
                assertEquals(
                    listOf(validJacketId to WearableType.JACKET.code),
                    lastWorn.filter { (id, _) -> id != Messages.NULL_UUID },
                )
                assertFalse(lastWorn.any { (id, _) -> id == missingShirtId || id == brokenShirtLinkId || id == missingShapeId || id == brokenShapeLinkId })

                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertTrue(validJacketId in cofTargets)
                assertFalse(missingShirtId in cofTargets)
                assertFalse(missingShapeId in cofTargets)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attachover persists COF wearable layer order descriptions and preserves stack order`(): Unit = runBlocking {
        val cofId = UUID(0, 110)
        val clothingId = UUID(0, 111)
        val rlvRootId = UUID(0, 112)
        val outfitsId = UUID(0, 113)
        val layerTwoId = UUID(0, 114)
        val layerThreeId = UUID(0, 115)

        val tattoo1Id = UUID(40, 1)
        val tattoo1AssetId = UUID(41, 1)
        val tattoo1CofLinkId = UUID(42, 1)
        val tattoo2Id = UUID(40, 2)
        val tattoo2AssetId = UUID(41, 2)
        val tattoo2LinkId = UUID(42, 2)
        val tattoo3Id = UUID(40, 3)
        val tattoo3AssetId = UUID(41, 3)
        val tattoo3LinkId = UUID(42, 3)

        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(clothingId, MockGrid.INV_ROOT, "Clothing", typeDefault = 5),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(layerTwoId, outfitsId, "LayerTwo", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(layerThreeId, outfitsId, "LayerThree", typeDefault = -1),
            )
            extraFolderItems[clothingId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = tattoo1Id,
                    parentId = clothingId,
                    name = "Base Tattoo",
                    assetType = 5,
                    invType = 18,
                    assetId = tattoo1AssetId,
                    flags = WearableType.TATTOO.code,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = tattoo2Id,
                    parentId = clothingId,
                    name = "Mid Tattoo",
                    assetType = 5,
                    invType = 18,
                    assetId = tattoo2AssetId,
                    flags = WearableType.TATTOO.code,
                ),
                MockGrid.MockInventoryItemSpec(
                    id = tattoo3Id,
                    parentId = clothingId,
                    name = "Top Tattoo",
                    assetType = 5,
                    invType = 18,
                    assetId = tattoo3AssetId,
                    flags = WearableType.TATTOO.code,
                ),
            )
            // COF starts with base tattoo link lacking an @1400 order description.
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = tattoo1CofLinkId,
                    parentId = cofId,
                    name = "Base Tattoo",
                    assetType = 24,
                    invType = 18,
                    assetId = tattoo1Id,
                    flags = WearableType.TATTOO.code,
                    desc = "",
                ),
            )
            extraFolderItems[layerTwoId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = tattoo2LinkId,
                    parentId = layerTwoId,
                    name = "Mid Tattoo",
                    assetType = 24,
                    invType = 18,
                    assetId = tattoo2Id,
                    flags = 0,
                ),
            )
            extraFolderItems[layerThreeId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = tattoo3LinkId,
                    parentId = layerThreeId,
                    name = "Top Tattoo",
                    assetType = 24,
                    invType = 18,
                    assetId = tattoo3Id,
                    flags = 0,
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-stack-order-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                // Deliver initial server wearables containing the base tattoo layer.
                grid.sendAgentWearablesUpdate(
                    listOf(WornWearable(WearableType.TATTOO, tattoo1Id, tattoo1AssetId, "Base Tattoo")),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "initial tattoo wearable synced") {
                    session.wornWearables.value[WearableType.TATTOO]?.takeIf { it.size == 1 }
                }
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(
                    relayId,
                    "Relay",
                    "@attachover:Outfits/LayerTwo=force,attachallover:Outfits/LayerThree=force,getinvworn:Outfits=112",
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 112") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 112 }?.second
                }

                val stacked = session.wornWearables.value[WearableType.TATTOO].orEmpty()
                assertEquals(listOf(tattoo1Id, tattoo2Id, tattoo3Id), stacked.map { it.itemId })

                // COF links in local inventory must carry @1400, @1401, @1402 descriptions.
                val cofItems = session.inventory.value.items[cofId].orEmpty()
                val descByTarget = cofItems.associate { it.assetId to it.description }
                assertEquals("@1400", descByTarget[tattoo1Id])
                assertEquals("@1401", descByTarget[tattoo2Id])
                assertEquals("@1402", descByTarget[tattoo3Id])

                // Server-side COF items must also have received the updated layer order descriptions.
                val serverCofDescByTarget = grid.extraFolderItems[cofId].orEmpty().associate { it.assetId to it.desc }
                assertEquals("@1400", serverCofDescByTarget[tattoo1Id])
                assertEquals("@1401", serverCofDescByTarget[tattoo2Id])
                assertEquals("@1402", serverCofDescByTarget[tattoo3Id])

                // Reconciling reversed wearables with COF restores exact stack order (simulating relogin).
                val reversed = mapOf(WearableType.TATTOO to stacked.reversed())
                val reconciled = WearableLayerOrderPlanner.reconcileWithCof(
                    wornWearables = reversed,
                    cofItems = cofItems,
                    resolveTargetId = { entry -> session.inventory.value.linkTargetId(entry) },
                )
                assertEquals(
                    listOf(tattoo1Id, tattoo2Id, tattoo3Id),
                    reconciled[WearableType.TATTOO].orEmpty().map { it.itemId },
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attach before AgentWearablesUpdate waits for sync and fails closed on timeout`(): Unit = runBlocking {
        val cofId = UUID(0, 120)
        val rlvRootId = UUID(0, 121)
        val outfitsId = UUID(0, 122)
        val formalId = UUID(0, 123)

        val existingShapeId = UUID(50, 1)
        val existingShapeAssetId = UUID(51, 1)
        val shirtId = UUID(50, 2)
        val shirtAssetId = UUID(51, 2)

        val wornPackets = java.util.concurrent.CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            onUdpPacket = { pkt ->
                if (pkt.messageId == Msg.AgentIsNowWearing) {
                    wornPackets += decodeAgentIsNowWearing(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(formalId, outfitsId, "Formal", typeDefault = -1),
            )
            extraFolderItems[formalId] = listOf(
                MockGrid.MockInventoryItemSpec(
                    id = shirtId,
                    parentId = formalId,
                    name = "Formal Shirt",
                    assetType = 5,
                    invType = 18,
                    assetId = shirtAssetId,
                    flags = WearableType.SHIRT.code,
                ),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-presync-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.rlvaWearablesSyncTimeoutMs = 150L
                session.connect(login)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()

                // 1. Before AgentWearablesUpdate arrives, @attach must time out and fail closed without sending AgentIsNowWearing.
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Formal=force,getinvworn:Outfits=113")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 113") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 113 }?.second
                }
                assertTrue("AgentIsNowWearing must not be sent before initial wearable sync", wornPackets.isEmpty())
                assertTrue("Worn wearables must remain empty when sync timed out", session.wornWearables.value.isEmpty())

                // 2. When AgentWearablesUpdate arrives during the wait window, @attach proceeds and preserves server wearables.
                session.rlvaWearablesSyncTimeoutMs = 3_000L
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Formal=force,getinvworn:Outfits=114")
                grid.sendAgentWearablesUpdate(
                    listOf(WornWearable(WearableType.SHAPE, existingShapeId, existingShapeAssetId, "Existing Shape")),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 114") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 114 }?.second
                }

                assertEquals(existingShapeId, session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()?.itemId)
                assertEquals(shirtId, session.wornWearables.value[WearableType.SHIRT]?.singleOrNull()?.itemId)
                assertTrue("AgentIsNowWearing must be sent after sync completes", wornPackets.isNotEmpty())
                val lastWorn = wornPackets.last()
                assertTrue("Existing shape must be preserved in AgentIsNowWearing", existingShapeId to WearableType.SHAPE.code in lastWorn)
                assertTrue("Attached shirt must be included in AgentIsNowWearing", shirtId to WearableType.SHIRT.code in lastWorn)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `viewer session blocks manual teleports and lures while seated under unsit restriction but allows force teleport`(): Unit = runBlocking {
        MockGrid().start().use { grid ->
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlva-unsit-tp-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                assertEquals(ConnectionState.CONNECTED, session.state.value)

                val _ = session.agentPosition.awaitStateValue(timeoutMs = 5_000L, what = "agent position") { it }
                val regionHandle = session.region.awaitStateValue(timeoutMs = 5_000L, what = "region handle") {
                    it?.handle?.takeIf { h -> h != 0L }
                }

                // Populate backStack with an unseated teleport so teleportBack() has a target.
                val handshakesBeforeInitialTp = grid.packetsReceived.count { it == Msg.RegionHandshakeReply }
                assertTrue(session.teleportLocal(100f, 100f, 30f))
                grid.awaitCondition(timeoutMs = 5_000L, what = "initial unseated teleport completed") {
                    it.packetsReceived.count { p -> p == Msg.TeleportLocationRequest } >= 1 &&
                        it.packetsReceived.count { p -> p == Msg.RegionHandshakeReply } > handshakesBeforeInitialTp
                }
                assertTrue(session.teleportHistory.value.backStack.isNotEmpty())

                val notices = java.util.concurrent.CopyOnWriteArrayList<ViewerNotice>()
                val noticeCollector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    session.notices.collect { notices += it }
                }
                try {
                    // Sit down and activate @unsit=n without blocking tploc/tplm/tplure.
                    // Even if a teleport handoff were still in flight, sitOnGround() latches seated
                    // synchronously and the arrival reset queues the re-sit for arrival (af0bbf0511).
                    // We also await MockGrid confirmation and session.isSeated so both sides are settled.
                    assertTrue(session.sitOnGround())
                    grid.awaitCondition(timeoutMs = 5_000L, what = "ground sit confirmed by MockGrid") { it.groundSeated }
                    val _ = session.isSeated.awaitStateValue(timeoutMs = 5_000L, what = "seated") {
                        if (it) it else null
                    }
                    val collarId = UUID.randomUUID()
                    session.setRlvaEnabled(true)
                    session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                    assertFalse(session.rlva.canUnsit())
                    assertTrue(session.rlva.canTeleportLocation())
                    assertTrue(session.rlva.canTeleportLandmark())
                    assertTrue(session.rlva.canAcceptTeleportLure())

                    val locBeforeBack = grid.packetsReceived.count { it == Msg.TeleportLocationRequest }
                    val historyBeforeBack = session.teleportHistory.value
                    notices.clear()
                    assertFalse(session.teleportBack())
                    delay(50)
                    assertEquals(locBeforeBack, grid.packetsReceived.count { it == Msg.TeleportLocationRequest })
                    assertEquals(historyBeforeBack, session.teleportHistory.value)
                    assertEquals(
                        1,
                        notices.filterIsInstance<ViewerNotice.Error>()
                            .count { it.text == "Teleporting while seated is restricted by RLVa" },
                    )

                    // Release @unsit=n, stand up, and navigate back once so forwardStack is populated.
                    session.rlva.releaseObject(collarId)
                    assertTrue(session.standUp())
                    val _ = session.isSeated.awaitStateValue(timeoutMs = 5_000L, what = "standing") {
                        if (!it) true else null
                    }
                    assertTrue(session.teleportBack())
                    grid.awaitCondition(timeoutMs = 3_000L, what = "unseated teleportBack delivered") {
                        it.packetsReceived.count { p -> p == Msg.TeleportLocationRequest } > locBeforeBack
                    }
                    assertTrue(session.teleportHistory.value.forwardStack.isNotEmpty())

                    // Sit down again and re-enable @unsit=n to test teleportForward() and every remaining manual teleport path.
                    assertTrue(session.sitOnGround())
                    // Await both MockGrid confirmation and seated state for the same arrival-reset reason as above.
                    grid.awaitCondition(timeoutMs = 5_000L, what = "second ground sit confirmed by MockGrid") { it.groundSeated }
                    val _ = session.isSeated.awaitStateValue(timeoutMs = 5_000L, what = "seated") {
                        if (it) it else null
                    }
                    session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                    assertFalse(session.rlva.canUnsit())

                    val locBefore = grid.packetsReceived.count { it == Msg.TeleportLocationRequest }
                    val lmBefore = grid.packetsReceived.count { it == Msg.TeleportLandmarkRequest }
                    val lurePacketsBefore = grid.packetsReceived.count { it == Msg.TeleportLureRequest }
                    val luresBefore = grid.lureAccepted.size
                    val historyBefore = session.teleportHistory.value
                    notices.clear()

                    // Every manual teleport entry point and lure acceptance must be blocked while seated under @unsit=n.
                    assertFalse(session.teleportLocal(120f, 120f, 30f))
                    assertFalse(session.teleportByRegionHandle(regionHandle + 1L, 128f, 128f, 30f))
                    session.teleportToLandmark(UUID.randomUUID(), "Blocked Landmark")
                    session.teleportHome()
                    assertFalse(session.teleportForward())
                    assertFalse(
                        session.teleportToHistoryEntry(
                            TeleportHistoryEntry("Mock", regionHandle, 120f, 120f, 30f, System.currentTimeMillis()),
                        ),
                    )
                    session.teleport("OtherRegion", 128f, 128f, 30f)
                    assertFalse(session.teleportToParcel(UUID.randomUUID()))
                    assertFalse(
                        session.teleportToParcel(
                            GroupParcelInfo(
                                ownerId = UUID.randomUUID(),
                                name = "Blocked Parcel",
                                globalX = 256000f + 64f,
                                globalY = 256000f + 64f,
                                globalZ = 30f,
                                simName = "OtherRegion",
                                parcelId = Messages.NULL_UUID,
                            ),
                        ),
                    )
                    val blockedLureId = UUID.randomUUID()
                    session.acceptOffer(
                        PendingOffer.Lure(
                            id = blockedLureId,
                            fromName = "Friend",
                            text = "Come here",
                            fromAgentId = UUID.randomUUID(),
                        ),
                    )

                    delay(100)
                    assertEquals(locBefore, grid.packetsReceived.count { it == Msg.TeleportLocationRequest })
                    assertEquals(lmBefore, grid.packetsReceived.count { it == Msg.TeleportLandmarkRequest })
                    assertEquals(lurePacketsBefore, grid.packetsReceived.count { it == Msg.TeleportLureRequest })
                    assertEquals(luresBefore, grid.lureAccepted.size)
                    assertEquals(historyBefore, session.teleportHistory.value)
                    assertNull(session.teleportSession.value)

                    val expectedError = "Teleporting while seated is restricted by RLVa"
                    val seatedErrors = notices.filterIsInstance<ViewerNotice.Error>().filter { it.text == expectedError }
                    assertEquals(10, seatedErrors.size)

                    // Scripted RLVa ForceTeleport (@tpto:...=force) must still execute while seated under @unsit=n.
                    // @tpto takes GLOBAL meters (see RlvaConventionTest): derive them from the
                    // current region handle so the target is local (150, 150, 35) in this region.
                    // Bare local coords decode to region handle 0 and are dropped.
                    val forceGlobalX = (regionHandle ushr 32) + 150L
                    val forceGlobalY = (regionHandle and 0xFFFFFFFFL) + 150L
                    grid.sendOwnerSay(collarId, "Collar", "@tpto:$forceGlobalX/$forceGlobalY/35=force")
                    grid.awaitCondition(timeoutMs = 3_000L, what = "ForceTeleport allowed while seated under @unsit=n") {
                        it.packetsReceived.count { p -> p == Msg.TeleportLocationRequest } > locBefore
                    }

                    // Stand up (after releasing @unsit=n), then re-apply @unsit=n while unseated: manual teleports and lures remain allowed.
                    session.rlva.releaseObject(collarId)
                    assertTrue(session.standUp())
                    val _ = session.isSeated.awaitStateValue(timeoutMs = 5_000L, what = "standing") {
                        if (!it) true else null
                    }
                    session.rlva.processCommand(collarId, "Collar", "@unsit=n")
                    assertFalse(session.rlva.canUnsit())

                    val locBeforeUnseated = grid.packetsReceived.count { it == Msg.TeleportLocationRequest }
                    assertTrue(session.teleportLocal(140f, 140f, 30f))
                    grid.awaitCondition(timeoutMs = 3_000L, what = "unseated teleportLocal allowed under @unsit=n") {
                        it.packetsReceived.count { p -> p == Msg.TeleportLocationRequest } > locBeforeUnseated
                    }

                    // Clear in-flight state from MockGrid's silent TeleportLocationRequest so acceptOffer(Lure) does not block in settleChildren().
                    session.cancelTeleportSession()
                    val allowedLureId = UUID.randomUUID()
                    session.acceptOffer(
                        PendingOffer.Lure(
                            id = allowedLureId,
                            fromName = "Friend",
                            text = "Come here",
                            fromAgentId = UUID.randomUUID(),
                        ),
                    )
                    grid.awaitCondition(timeoutMs = 3_000L, what = "unseated lure allowed under @unsit=n") {
                        allowedLureId in it.lureAccepted
                    }
                } finally {
                    noticeCollector.cancel()
                }

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    private fun decodeRezSingleAttachmentFromInv(body: ByteArray): Pair<UUID, Int> {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        val itemId = r.uuid()
        r.uuid() // OwnerID
        val attachmentPt = r.u8()
        return itemId to attachmentPt
    }

    private fun decodeRezMultipleAttachmentsFromInv(body: ByteArray): Pair<Boolean, List<Pair<UUID, Int>>> {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        r.uuid() // CompoundMsgID
        r.u8() // TotalObjects
        val firstDetachAll = r.bool()
        val count = r.u8()
        val items = List(count) {
            val itemId = r.uuid()
            r.uuid() // OwnerID
            val attachmentPt = r.u8()
            r.u32() // ItemFlags
            r.u32() // GroupMask
            r.u32() // EveryoneMask
            r.u32() // NextOwnerMask
            r.str1() // Name
            r.str1() // Description
            itemId to attachmentPt
        }
        return firstDetachAll to items
    }

    @Test
    fun `shared attach and attachall preserve stacked wearables in order and sync COF without clobbering unrelated slots`(): Unit = runBlocking {
        val cofId = UUID(0, 130)
        val rlvRootId = UUID(0, 131)
        val outfitsId = UUID(0, 132)
        val formalId = UUID(0, 133)
        val extrasId = UUID(0, 134)

        val priorShapeId = UUID(60, 1)
        val priorShapeAssetId = UUID(61, 1)
        val priorPantsId = UUID(60, 2)
        val priorPantsAssetId = UUID(61, 2)
        val priorTattooId = UUID(60, 3)
        val priorTattooAssetId = UUID(61, 3)
        val priorShirtId = UUID(60, 4)
        val priorShirtAssetId = UUID(61, 4)

        val tattoo1Id = UUID(60, 10)
        val tattoo1AssetId = UUID(61, 10)
        val tattoo2Id = UUID(60, 11)
        val tattoo2AssetId = UUID(61, 11)
        val shirt1Id = UUID(60, 12)
        val shirt1AssetId = UUID(61, 12)
        val shirt2Id = UUID(60, 13)
        val shirt2AssetId = UUID(61, 13)
        val tattoo3Id = UUID(60, 14)
        val tattoo3AssetId = UUID(61, 14)

        val wornPackets = java.util.concurrent.CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            onUdpPacket = { pkt ->
                if (pkt.messageId == Msg.AgentIsNowWearing) {
                    wornPackets += decodeAgentIsNowWearing(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(formalId, outfitsId, "Formal", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(extrasId, formalId, "Extras", typeDefault = -1),
            )
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(62, 1), cofId, "Base Shape", assetType = 24, invType = 18, assetId = priorShapeId, flags = WearableType.SHAPE.code),
                MockGrid.MockInventoryItemSpec(UUID(62, 2), cofId, "Base Pants", assetType = 24, invType = 18, assetId = priorPantsId, flags = WearableType.PANTS.code),
                MockGrid.MockInventoryItemSpec(UUID(62, 3), cofId, "Old Tattoo", assetType = 24, invType = 18, assetId = priorTattooId, flags = WearableType.TATTOO.code),
                MockGrid.MockInventoryItemSpec(UUID(62, 4), cofId, "Old Shirt", assetType = 24, invType = 18, assetId = priorShirtId, flags = WearableType.SHIRT.code),
            )
            // Intentional out-of-order entries with @1401 / @1400 descriptions to verify WearableLayerOrderCodec ordering.
            extraFolderItems[formalId] = listOf(
                MockGrid.MockInventoryItemSpec(tattoo2Id, formalId, "Tattoo Top", assetType = 5, invType = 18, assetId = tattoo2AssetId, flags = WearableType.TATTOO.code, desc = "@1401"),
                MockGrid.MockInventoryItemSpec(tattoo1Id, formalId, "Tattoo Base", assetType = 5, invType = 18, assetId = tattoo1AssetId, flags = WearableType.TATTOO.code, desc = "@1400"),
                MockGrid.MockInventoryItemSpec(shirt1Id, formalId, "Shirt Under", assetType = 5, invType = 18, assetId = shirt1AssetId, flags = WearableType.SHIRT.code, desc = "@400"),
                MockGrid.MockInventoryItemSpec(shirt2Id, formalId, "Shirt Over", assetType = 5, invType = 18, assetId = shirt2AssetId, flags = WearableType.SHIRT.code, desc = "@401"),
            )
            extraFolderItems[extrasId] = listOf(
                MockGrid.MockInventoryItemSpec(tattoo3Id, extrasId, "Tattoo Accent", assetType = 5, invType = 18, assetId = tattoo3AssetId, flags = WearableType.TATTOO.code, desc = "@1402"),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-stacked-wearables-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                grid.sendAgentWearablesUpdate(
                    listOf(
                        WornWearable(WearableType.SHAPE, priorShapeId, priorShapeAssetId, "Base Shape"),
                        WornWearable(WearableType.PANTS, priorPantsId, priorPantsAssetId, "Base Pants"),
                        WornWearable(WearableType.TATTOO, priorTattooId, priorTattooAssetId, "Old Tattoo"),
                        WornWearable(WearableType.SHIRT, priorShirtId, priorShirtAssetId, "Old Shirt"),
                    ),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "initial wearables synced") {
                    session.wornWearables.value[WearableType.SHIRT]?.takeIf { it.size == 1 }
                }
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                // 1. @attach:Outfits/Formal=force clears prior tattoo & shirt once, wears both tattoo and both shirt layers in order, leaves shape & pants untouched.
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Formal=force,getinvworn:Outfits=120")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 120") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 120 }?.second
                }

                assertEquals(
                    listOf(tattoo1Id, tattoo2Id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                assertEquals(
                    listOf(shirt1Id, shirt2Id),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )
                assertEquals(listOf(priorShapeId), session.wornWearables.value[WearableType.SHAPE].orEmpty().map { it.itemId })
                assertEquals(listOf(priorPantsId), session.wornWearables.value[WearableType.PANTS].orEmpty().map { it.itemId })

                val lastWornAttach = wornPackets.last()
                assertEquals(
                    listOf(tattoo1Id, tattoo2Id),
                    lastWornAttach.filter { (_, code) -> code == WearableType.TATTOO.code }.map { it.first },
                )
                assertEquals(
                    listOf(shirt1Id, shirt2Id),
                    lastWornAttach.filter { (_, code) -> code == WearableType.SHIRT.code }.map { it.first },
                )

                val cofTargetsAfterAttach = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertEquals(setOf(priorShapeId, priorPantsId, tattoo1Id, tattoo2Id, shirt1Id, shirt2Id), cofTargetsAfterAttach)
                assertFalse("Prior tattoo must be removed from COF", priorTattooId in cofTargetsAfterAttach)
                assertFalse("Prior shirt must be removed from COF", priorShirtId in cofTargetsAfterAttach)

                // 2. @attachall:Outfits/Formal=force recursively wears all 3 tattoo layers and both shirt layers in order.
                grid.sendOwnerSay(relayId, "Relay", "@attachall:Outfits/Formal=force,getinvworn:Outfits=121")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 121") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 121 }?.second
                }

                assertEquals(
                    listOf(tattoo1Id, tattoo2Id, tattoo3Id),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                assertEquals(
                    listOf(shirt1Id, shirt2Id),
                    session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId },
                )
                val lastWornAttachAll = wornPackets.last()
                assertEquals(
                    listOf(tattoo1Id, tattoo2Id, tattoo3Id),
                    lastWornAttachAll.filter { (_, code) -> code == WearableType.TATTOO.code }.map { it.first },
                )
                val cofTargetsAfterAttachAll = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertEquals(
                    setOf(priorShapeId, priorPantsId, tattoo1Id, tattoo2Id, tattoo3Id, shirt1Id, shirt2Id),
                    cofTargetsAfterAttachAll,
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attachall with conflicting single-layer wearables wears only final item and avoids orphan COF links`(): Unit = runBlocking {
        val cofId = UUID(0, 140)
        val rlvRootId = UUID(0, 141)
        val outfitsId = UUID(0, 142)
        val alphaId = UUID(0, 143)
        val betaId = UUID(0, 144)

        val priorShapeId = UUID(65, 1)
        val priorShapeAssetId = UUID(66, 1)
        val shape1Id = UUID(65, 2)
        val shape1AssetId = UUID(66, 2)
        val shape2Id = UUID(65, 3)
        val shape2AssetId = UUID(66, 3)

        val wornPackets = java.util.concurrent.CopyOnWriteArrayList<List<Pair<UUID, Int>>>()
        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            onUdpPacket = { pkt ->
                if (pkt.messageId == Msg.AgentIsNowWearing) {
                    wornPackets += decodeAgentIsNowWearing(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(alphaId, outfitsId, "A_First", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(betaId, outfitsId, "B_Second", typeDefault = -1),
            )
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(67, 1), cofId, "Prior Shape", assetType = 24, invType = 18, assetId = priorShapeId, flags = WearableType.SHAPE.code),
            )
            extraFolderItems[alphaId] = listOf(
                MockGrid.MockInventoryItemSpec(shape1Id, alphaId, "Shape One", assetType = 13, invType = 18, assetId = shape1AssetId, flags = WearableType.SHAPE.code),
            )
            extraFolderItems[betaId] = listOf(
                MockGrid.MockInventoryItemSpec(shape2Id, betaId, "Shape Two", assetType = 13, invType = 18, assetId = shape2AssetId, flags = WearableType.SHAPE.code),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-single-layer-conflict-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                grid.sendAgentWearablesUpdate(
                    listOf(WornWearable(WearableType.SHAPE, priorShapeId, priorShapeAssetId, "Prior Shape")),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "initial shape synced") {
                    session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()
                }
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@attachall:Outfits=force,getinvworn:Outfits=122")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 122") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 122 }?.second
                }

                // Only the final resolved shape (shape2Id) is worn in state and AgentIsNowWearing.
                assertEquals(
                    listOf(shape2Id),
                    session.wornWearables.value[WearableType.SHAPE].orEmpty().map { it.itemId },
                )
                val lastWorn = wornPackets.last()
                assertEquals(
                    listOf(shape2Id),
                    lastWorn.filter { (_, code) -> code == WearableType.SHAPE.code }.map { it.first },
                )

                // COF must link ONLY shape2Id — neither priorShapeId nor overwritten shape1Id.
                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertEquals(setOf(shape2Id), cofTargets)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attach on known shared attachment point replaces once and appends subsequent items`(): Unit = runBlocking {
        val cofId = UUID(0, 150)
        val rlvRootId = UUID(0, 151)
        val outfitsId = UUID(0, 152)
        val cuffsId = UUID(0, 153)

        val priorCuffId = UUID(70, 1)
        val cuff1Id = UUID(70, 2)
        val cuff2Id = UUID(70, 3)
        val rightForearmPt = 21

        val singleRezzed = java.util.concurrent.CopyOnWriteArrayList<Pair<UUID, Int>>()
        val grid = MockGrid().apply {
            onUdpPacket = { pkt ->
                if (pkt.messageId == Msg.RezSingleAttachmentFromInv) {
                    singleRezzed += decodeRezSingleAttachmentFromInv(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(cuffsId, outfitsId, "Cuffs", typeDefault = -1),
            )
            extraFolderItems[cuffsId] = listOf(
                MockGrid.MockInventoryItemSpec(cuff1Id, cuffsId, "Cuff Inner", assetType = 6, invType = 6, assetId = UUID(71, 2)),
                MockGrid.MockInventoryItemSpec(cuff2Id, cuffsId, "Cuff Outer", assetType = 6, invType = 6, assetId = UUID(71, 3)),
            )
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(72, 1), cofId, "Old Forearm Cuff", assetType = 24, invType = 6, assetId = priorCuffId),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-shared-pt-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)

                // Seed known point 21 for priorCuff, cuff1, and cuff2 via local attach tracking.
                val priorCuffItem = InventoryItem(priorCuffId, MockGrid.INV_ROOT, "Old Forearm Cuff", assetType = 6, invType = 6, description = "", assetId = UUID(71, 1))
                val cuff1Item = InventoryItem(cuff1Id, cuffsId, "Cuff Inner", assetType = 6, invType = 6, description = "", assetId = UUID(71, 2))
                val cuff2Item = InventoryItem(cuff2Id, cuffsId, "Cuff Outer", assetType = 6, invType = 6, description = "", assetId = UUID(71, 3))
                assertTrue(session.attachInventoryItem(priorCuffItem, attachmentPt = rightForearmPt, add = true))
                assertTrue(session.attachInventoryItem(cuff1Item, attachmentPt = rightForearmPt, add = true))
                assertTrue(session.attachInventoryItem(cuff2Item, attachmentPt = rightForearmPt, add = true))
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "seed attach packets received") {
                    singleRezzed.takeIf { it.size >= 3 }
                }

                singleRezzed.clear()
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Cuffs=force,getinvworn:Outfits=123")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 123") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 123 }?.second
                }

                // First attachment replaces on rightForearmPt; second appends with rightForearmPt | 0x80.
                assertEquals(
                    listOf(
                        cuff1Id to rightForearmPt,
                        cuff2Id to (rightForearmPt or Messages.ATTACHMENT_ADD_FLAG),
                    ),
                    singleRezzed.toList(),
                )
                val worn = session.wornItemIdsSnapshot()
                assertTrue("First cuff must stay worn", cuff1Id in worn)
                assertTrue("Second cuff must stay worn", cuff2Id in worn)
                assertFalse("Displaced prior cuff must be removed from worn set", priorCuffId in worn)

                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertTrue("First cuff must be linked in COF", cuff1Id in cofTargets)
                assertTrue("Second cuff must be linked in COF", cuff2Id in cofTargets)
                assertFalse("Displaced prior cuff must be removed from COF", priorCuffId in cofTargets)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attach with multiple unknown-point attachments honors replaceExisting via RezMultipleAttachmentsFromInv`(): Unit = runBlocking {
        val cofId = UUID(0, 160)
        val rlvRootId = UUID(0, 161)
        val outfitsId = UUID(0, 162)
        val propsId = UUID(0, 163)

        val prop1Id = UUID(75, 1)
        val prop2Id = UUID(75, 2)

        val multiRezzed = java.util.concurrent.CopyOnWriteArrayList<Pair<Boolean, List<Pair<UUID, Int>>>>()
        val singleRezzed = java.util.concurrent.CopyOnWriteArrayList<Pair<UUID, Int>>()
        val grid = MockGrid().apply {
            onUdpPacket = { pkt ->
                when (pkt.messageId) {
                    Msg.RezMultipleAttachmentsFromInv -> multiRezzed += decodeRezMultipleAttachmentsFromInv(pkt.body)
                    Msg.RezSingleAttachmentFromInv -> singleRezzed += decodeRezSingleAttachmentFromInv(pkt.body)
                }
            }
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(propsId, outfitsId, "Props", typeDefault = -1),
            )
            extraFolderItems[propsId] = listOf(
                MockGrid.MockInventoryItemSpec(prop1Id, propsId, "Prop One", assetType = 6, invType = 6, assetId = UUID(76, 1)),
                MockGrid.MockInventoryItemSpec(prop2Id, propsId, "Prop Two", assetType = 6, invType = 6, assetId = UUID(76, 2)),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-multi-unknown-pt-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@attach:Outfits/Props=force,getinvworn:Outfits=124")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 124") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 124 }?.second
                }

                assertTrue("Multiple unknown-point attachments must not use RezSingleAttachmentFromInv", singleRezzed.isEmpty())
                assertEquals(1, multiRezzed.size)
                val (firstDetachAll, items) = multiRezzed.single()
                assertFalse("firstDetachAll must be false", firstDetachAll)
                assertEquals(
                    listOf(
                        prop1Id to 0,
                        prop2Id to 0,
                    ),
                    items,
                )
                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertEquals(setOf(prop1Id, prop2Id), cofTargets)

                multiRezzed.clear()
                grid.sendOwnerSay(relayId, "Relay", "@attachover:Outfits/Props=force,getinvworn:Outfits=125")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 125") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 125 }?.second
                }
                assertEquals(1, multiRezzed.size)
                val (addFirstDetachAll, addItems) = multiRezzed.single()
                assertFalse("firstDetachAll must be false for attachover", addFirstDetachAll)
                assertEquals(
                    listOf(
                        prop1Id to Messages.ATTACHMENT_ADD_FLAG,
                        prop2Id to Messages.ATTACHMENT_ADD_FLAG,
                    ),
                    addItems,
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `shared attach respects locked wearable slot and does not clear prior layers`(): Unit = runBlocking {
        val cofId = UUID(0, 170)
        val rlvRootId = UUID(0, 171)
        val outfitsId = UUID(0, 172)
        val tattoosId = UUID(0, 173)

        val lockedTattooId = UUID(80, 1)
        val lockedTattooAssetId = UUID(81, 1)
        val newTattoo1Id = UUID(80, 2)
        val newTattoo1AssetId = UUID(81, 2)
        val newTattoo2Id = UUID(80, 3)
        val newTattoo2AssetId = UUID(81, 3)

        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(tattoosId, outfitsId, "Tattoos", typeDefault = -1),
            )
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(82, 1), cofId, "Locked Tattoo", assetType = 24, invType = 18, assetId = lockedTattooId, flags = WearableType.TATTOO.code),
            )
            extraFolderItems[tattoosId] = listOf(
                MockGrid.MockInventoryItemSpec(newTattoo1Id, tattoosId, "New Tattoo 1", assetType = 5, invType = 18, assetId = newTattoo1AssetId, flags = WearableType.TATTOO.code),
                MockGrid.MockInventoryItemSpec(newTattoo2Id, tattoosId, "New Tattoo 2", assetType = 5, invType = 18, assetId = newTattoo2AssetId, flags = WearableType.TATTOO.code),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-locked-slot-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                grid.sendAgentWearablesUpdate(
                    listOf(WornWearable(WearableType.TATTOO, lockedTattooId, lockedTattooAssetId, "Locked Tattoo")),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "locked tattoo synced") {
                    session.wornWearables.value[WearableType.TATTOO]?.singleOrNull()
                }
                session.setRlvaEnabled(true)

                val relayId = UUID.randomUUID()
                grid.sendOwnerSay(relayId, "Relay", "@remoutfit:tattoo=n,attach:Outfits/Tattoos=force,getinvworn:Outfits=125")
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel 125") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == 125 }?.second
                }

                // Locked tattoo slot must remain untouched and neither new tattoo may replace it.
                assertEquals(
                    listOf(lockedTattooId),
                    session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId },
                )
                val cofTargets = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertEquals(setOf(lockedTattooId), cofTargets)

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `CofSyncCoordinator syncAddItems never creates a COF link for an item present in replacedItemIds`(): Unit = runBlocking {
        val rootId = UUID(0, 180)
        val cofId = UUID(0, 181)
        val supersededShape = InventoryItem(UUID(85, 1), rootId, "Superseded Shape", assetType = 13, invType = 18, description = "", assetId = UUID(86, 1), flags = WearableType.SHAPE.code)
        val finalShape = InventoryItem(UUID(85, 2), rootId, "Final Shape", assetType = 13, invType = 18, description = "", assetId = UUID(86, 2), flags = WearableType.SHAPE.code)

        val createdTargets = mutableListOf<String>()
        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = false
            override suspend fun purgeFolder(folderId: String): Boolean = false
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String {
                createdTargets += targetId
                return UUID.randomUUID().toString()
            }
            override suspend fun createLinks(
                folderId: String,
                links: List<AisLinkRequest>,
            ): List<String?> = links.map { req ->
                createLink(folderId, req.targetId, req.assetType, req.invType, req.name, req.description)
            }
        }
        val repo = InventoryRepository(ais, UdpInventoryDataSource())
        val invFlow = MutableStateFlow(
            InventoryState(
                rootId = rootId,
                folders = mapOf(
                    rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                    cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                ),
                items = mapOf(
                    cofId to emptyList(),
                    rootId to listOf(supersededShape, finalShape),
                ),
                loaded = setOf(cofId, rootId),
            ),
        )
        val coordinator = CofSyncCoordinator(
            mutex = Mutex(),
            currentCofId = { cofId },
            inventoryFlow = invFlow,
            fetchFolder = { error("COF already loaded") },
            repositoryProvider = { repo },
            onSyncFailure = { msg, cause -> error("Unexpected sync failure: $msg ($cause)") },
        )

        val ok = coordinator.syncAddItems(
            itemsToLink = listOf(supersededShape, finalShape),
            replacedItemIds = setOf(supersededShape.id),
        )
        assertTrue(ok)
        assertEquals(listOf(finalShape.id.toString()), createdTargets)
        val cofTargets = invFlow.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
        assertEquals(setOf(finalShape.id), cofTargets)
    }

    @Test
    fun `scripted #RLV attach attachover attachall and detach bypass global manual locks while keeping manual and per-target locks enforced`(): Unit = runBlocking {
        val cofId = UUID(0, 190)
        val rlvRootId = UUID(0, 191)
        val outfitsId = UUID(0, 192)
        val formalId = UUID(0, 193)
        val formalSubId = UUID(0, 194)
        val extraId = UUID(0, 195)
        val lockedFolderId = UUID(0, 196)

        val shirtId = UUID(90, 1)
        val shirtAssetId = UUID(91, 1)
        val pantsId = UUID(90, 2)
        val pantsAssetId = UUID(91, 2)
        val staleJacketId = UUID(90, 3)
        val staleJacketAssetId = UUID(91, 3)
        val badgeId = UUID(90, 4)
        val subCuffId = UUID(90, 5)
        val extraTattooId = UUID(90, 6)
        val extraTattooAssetId = UUID(91, 6)
        val lockedFolderItemId = UUID(90, 7)
        val shapeId = UUID(90, 8)
        val shapeAssetId = UUID(91, 8)

        val grid = MockGrid().apply {
            suppressAgentWearablesUpdate = true
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(formalId, outfitsId, "Formal", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(formalSubId, formalId, "Accessories", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(extraId, outfitsId, "Extra", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(lockedFolderId, outfitsId, "Locked", typeDefault = -1),
            )
            extraFolderItems[cofId] = listOf(
                MockGrid.MockInventoryItemSpec(UUID(92, 1), cofId, "Base Shape", assetType = 24, invType = 18, assetId = shapeId, flags = WearableType.SHAPE.code),
                // Stale COF link for an unworn jacket that lives in #RLV/Outfits/Formal (tests stale COF cleanup on detach).
                MockGrid.MockInventoryItemSpec(UUID(92, 2), cofId, "Stale Formal Jacket", assetType = 24, invType = 18, assetId = staleJacketId, flags = WearableType.JACKET.code),
            )
            extraFolderItems[formalId] = listOf(
                MockGrid.MockInventoryItemSpec(shirtId, formalId, "Formal Shirt", assetType = 5, invType = 18, assetId = shirtAssetId, flags = WearableType.SHIRT.code),
                MockGrid.MockInventoryItemSpec(pantsId, formalId, "Formal Pants", assetType = 5, invType = 18, assetId = pantsAssetId, flags = WearableType.PANTS.code),
                MockGrid.MockInventoryItemSpec(staleJacketId, formalId, "Stale Formal Jacket", assetType = 5, invType = 18, assetId = staleJacketAssetId, flags = WearableType.JACKET.code),
                MockGrid.MockInventoryItemSpec(badgeId, formalId, "Formal Badge", assetType = 6, invType = 6, assetId = UUID(91, 4)),
                MockGrid.MockInventoryItemSpec(shapeId, formalId, "Base Shape", assetType = 13, invType = 18, assetId = shapeAssetId, flags = WearableType.SHAPE.code),
            )
            extraFolderItems[formalSubId] = listOf(
                MockGrid.MockInventoryItemSpec(subCuffId, formalSubId, "Sub Cuff", assetType = 6, invType = 6, assetId = UUID(91, 5)),
            )
            extraFolderItems[extraId] = listOf(
                MockGrid.MockInventoryItemSpec(extraTattooId, extraId, "Extra Tattoo", assetType = 5, invType = 18, assetId = extraTattooAssetId, flags = WearableType.TATTOO.code),
            )
            extraFolderItems[lockedFolderId] = listOf(
                MockGrid.MockInventoryItemSpec(lockedFolderItemId, lockedFolderId, "Locked Charm", assetType = 6, invType = 6, assetId = UUID(91, 7)),
            )
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-global-manual-lock-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                grid.sendAgentWearablesUpdate(
                    listOf(WornWearable(WearableType.SHAPE, shapeId, shapeAssetId, "Base Shape")),
                )
                val _ = grid.awaitState(timeoutMs = 5_000L, what = "initial shape synced") {
                    session.wornWearables.value[WearableType.SHAPE]?.singleOrNull()
                }
                session.setRlvaEnabled(true)

                suspend fun awaitReply(channel: Int): String = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel $channel") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == channel }?.second
                }

                val collarId = UUID.randomUUID()
                // Lock all global manual outfit and attachment controls.
                grid.sendOwnerSay(
                    collarId,
                    "Collar",
                    "@addattach=n,defaultwear=n,remattach=n,addoutfit=n,remoutfit=n,version=201",
                )
                val _ = awaitReply(201)

                // Manual wear and attach must remain blocked by the global locks.
                val manualShirt = InventoryItem(shirtId, formalId, "Formal Shirt", assetType = 5, invType = 18, description = "", assetId = shirtAssetId, flags = WearableType.SHIRT.code)
                val manualBadge = InventoryItem(badgeId, formalId, "Formal Badge", assetType = 6, invType = 6, description = "", assetId = UUID(91, 4))
                assertFalse("Manual wear must be blocked by global @addoutfit=n", session.wearItem(manualShirt))
                assertFalse("Manual attach must be blocked by global @addattach=n / @defaultwear=n", session.attachInventoryItem(manualBadge, attachmentPt = 0, add = true))

                // 1. Scripted @attach:Outfits/Formal=force wears unlocked wearables and attachment under global manual locks.
                grid.sendOwnerSay(collarId, "Collar", "@attach:Outfits/Formal=force,getinvworn:Outfits=202")
                val _ = awaitReply(202)
                assertTrue(shirtId in session.wornWearables.value[WearableType.SHIRT].orEmpty().map { it.itemId })
                assertTrue(pantsId in session.wornWearables.value[WearableType.PANTS].orEmpty().map { it.itemId })
                assertTrue(badgeId in session.wornItemIdsSnapshot())
                assertFalse("Non-recursive @attach must not wear descendant folder item", subCuffId in session.wornItemIdsSnapshot())

                // Manual remove and detach must remain blocked by global @remoutfit=n / @remattach=n.
                assertFalse("Manual removeWearable must be blocked by global @remoutfit=n", session.removeWearable(WearableType.SHIRT))
                assertFalse("Manual detachInventoryItem must be blocked by global @remattach=n", session.detachInventoryItem(badgeId))

                // 2. Scripted @attachover:Outfits/Extra=force adds unlocked wearable under global manual locks.
                grid.sendOwnerSay(collarId, "Collar", "@attachover:Outfits/Extra=force,getinvworn:Outfits=203")
                val _ = awaitReply(203)
                assertTrue(extraTattooId in session.wornWearables.value[WearableType.TATTOO].orEmpty().map { it.itemId })

                // 3. Scripted @attachall:Outfits/Formal=force recursively wears descendant Sub Cuff under global manual locks.
                grid.sendOwnerSay(collarId, "Collar", "@attachall:Outfits/Formal=force,getinvworn:Outfits=204")
                val _ = awaitReply(204)
                assertTrue(subCuffId in session.wornItemIdsSnapshot())

                // 4. Per-layer @remoutfit:pants=n blocks pants detach while @detach:Outfits/Formal=force removes unlocked shirt, badge, and stale jacket COF link, keeping body part shape intact.
                grid.sendOwnerSay(collarId, "Collar", "@remoutfit:pants=n,detach:Outfits/Formal=force,getinvworn:Outfits=205")
                val _ = awaitReply(205)
                assertTrue("Unlocked shirt must be detached by scripted #RLV detach under global @remoutfit=n", session.wornWearables.value[WearableType.SHIRT].orEmpty().isEmpty())
                assertTrue("Per-layer @remoutfit:pants=n must still block scripted detach of pants", pantsId in session.wornWearables.value[WearableType.PANTS].orEmpty().map { it.itemId })
                assertTrue("Body part shape must remain protected on scripted detach", shapeId in session.wornWearables.value[WearableType.SHAPE].orEmpty().map { it.itemId })
                assertFalse("Unlocked badge must be detached by scripted #RLV detach under global @remattach=n", badgeId in session.wornItemIdsSnapshot())
                val cofTargetsAfterDetach = session.inventory.value.items[cofId].orEmpty().mapNotNull { it.assetId }.toSet()
                assertFalse("Stale jacket COF link must be cleaned up under global @remoutfit=n", staleJacketId in cofTargetsAfterDetach)
                assertFalse("Detached shirt COF link must be removed", shirtId in cofTargetsAfterDetach)

                // 5. Per-layer @addoutfit:shirt=n and folder @attach:Outfits/Locked=n still block scripted #RLV attach.
                grid.sendOwnerSay(collarId, "Collar", "@addoutfit:shirt=n,attach:Outfits/Locked=n,attach:Outfits/Formal=force,attach:Outfits/Locked=force,getinvworn:Outfits=206")
                val _ = awaitReply(206)
                assertTrue("Per-layer @addoutfit:shirt=n must block scripted attach of shirt", session.wornWearables.value[WearableType.SHIRT].orEmpty().isEmpty())
                assertFalse("Folder @attach:Outfits/Locked=n must block scripted attach of Locked Charm", lockedFolderItemId in session.wornItemIdsSnapshot())
                assertTrue("Unlocked badge in same folder must still attach", badgeId in session.wornItemIdsSnapshot())

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `RLVa shared attaches guard known-point, single unknown-point, and batch unknown-point items in pendingOptimisticCofAdds and clear on completion, error, and timeout`(): Unit = runBlocking {
        val cofId = UUID(0, 210)
        val rlvRootId = UUID(0, 211)
        val outfitsId = UUID(0, 212)
        val mixedFolderId = UUID(0, 213)
        val singleFolderId = UUID(0, 214)
        val errorFolderId = UUID(0, 215)
        val timeoutFolderId = UUID(0, 216)

        val knownPtId = UUID(95, 1)
        val batchUnknown1Id = UUID(95, 2)
        val batchUnknown2Id = UUID(95, 3)
        val singleUnknownId = UUID(95, 4)
        val errorItemId = UUID(95, 5)
        val timeoutItemId = UUID(95, 6)

        val grid = MockGrid().apply {
            extraSkeletonFolders += listOf(
                MockGrid.MockInventoryFolderSpec(cofId, MockGrid.INV_ROOT, "Current Outfit", typeDefault = 46),
                MockGrid.MockInventoryFolderSpec(rlvRootId, MockGrid.INV_ROOT, "#RLV", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(outfitsId, rlvRootId, "Outfits", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(mixedFolderId, outfitsId, "Mixed", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(singleFolderId, outfitsId, "Single", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(errorFolderId, outfitsId, "Err", typeDefault = -1),
                MockGrid.MockInventoryFolderSpec(timeoutFolderId, outfitsId, "Timeout", typeDefault = -1),
            )
            extraFolderItems[mixedFolderId] = listOf(
                MockGrid.MockInventoryItemSpec(knownPtId, mixedFolderId, "Known Pt Cuff", assetType = 6, invType = 6, assetId = UUID(96, 1)),
                MockGrid.MockInventoryItemSpec(batchUnknown1Id, mixedFolderId, "Unknown Prop A", assetType = 6, invType = 6, assetId = UUID(96, 2)),
                MockGrid.MockInventoryItemSpec(batchUnknown2Id, mixedFolderId, "Unknown Prop B", assetType = 6, invType = 6, assetId = UUID(96, 3)),
            )
            extraFolderItems[singleFolderId] = listOf(
                MockGrid.MockInventoryItemSpec(singleUnknownId, singleFolderId, "Single Unknown", assetType = 6, invType = 6, assetId = UUID(96, 4)),
            )
            extraFolderItems[errorFolderId] = listOf(
                MockGrid.MockInventoryItemSpec(errorItemId, errorFolderId, "Error Item", assetType = 6, invType = 6, assetId = UUID(96, 5)),
            )
            extraFolderItems[timeoutFolderId] = listOf(
                MockGrid.MockInventoryItemSpec(timeoutItemId, timeoutFolderId, "Timeout Item", assetType = 6, invType = 6, assetId = UUID(96, 6)),
            )
        }

        val createLinksBatches = java.util.Collections.synchronizedList(mutableListOf<List<String>>())
        var enteredSync = kotlinx.coroutines.CompletableDeferred<Unit>()
        var releaseSync = kotlinx.coroutines.CompletableDeferred<Unit>()
        var failSync = false
        var hangSync = false

        val ais = object : AisOperations {
            override suspend fun copyCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun moveCategory(folderId: String, targetFolderId: String): String = error("unused")
            override suspend fun createFolder(parentId: String, name: String, folderType: Int): String = error("unused")
            override suspend fun renameFolder(folderId: String, newName: String): String = error("unused")
            override suspend fun deleteFolder(folderId: String): Boolean = true
            override suspend fun purgeFolder(folderId: String): Boolean = true
            override suspend fun moveItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun copyItem(itemId: String, targetFolderId: String, newName: String): String = error("unused")
            override suspend fun renameItem(itemId: String, newName: String): String = error("unused")
            override suspend fun deleteItem(itemId: String): Boolean = true
            override suspend fun postInventory(folderId: String, jsonPayload: String): String = error("unused")
            override suspend fun createLink(
                folderId: String,
                targetId: String,
                assetType: Int,
                invType: Int,
                name: String,
                description: String,
            ): String = UUID.randomUUID().toString()

            override suspend fun createLinks(folderId: String, links: List<AisLinkRequest>): List<String?> {
                val _ = createLinksBatches.add(links.map { it.targetId })
                val _ = enteredSync.complete(Unit)
                if (hangSync) {
                    delay(10_000L)
                } else {
                    releaseSync.await()
                }
                if (failSync) {
                    throw java.io.IOException("Simulated RLVa COF sync error")
                }
                return links.map { UUID.randomUUID().toString() }
            }
        }

        grid.start().use {
            val http = UrlConnectionHttp(app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val login = LoginClient.login(
                    http,
                    LoginRequest(Grid("mock", "Mock", grid.loginUrl), "Mock Resident", "pw", deviceId = "rlv-optimistic-cof-add-test"),
                )
                val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
                session.connect(login)
                session.setRlvaEnabled(true)

                // Override inventory repository so we can deterministically pause COF sync mid-flight.
                val repo = InventoryRepository(aisClient = ais, udpDataSource = UdpInventoryDataSource())
                ViewerSession::class.java.getDeclaredField("inventoryRepoOverrideForTest").apply { isAccessible = true }.set(session, repo)

                // Ensure self avatar exists in SceneStore so reconcileAttachmentLifecycle processes Attached events.
                val selfId = session.selfId!!
                val selfLocalId = session.scene.findByFullId(selfId)?.localId ?: 900L.also {
                    session.scene.putForTest(app.linkpoint.core.scene.SimObject(localId = it, fullId = selfId, pcode = app.linkpoint.core.scene.PCode.AVATAR))
                }
                // Pre-register a known attachment point for knownPtId so it takes the known-point recordAttach branch.
                session.attachmentStateReconciler.recordAttach(listOf(knownPtId), attachmentPt = 5)

                val reconcileMethod = ViewerSession::class.java.getDeclaredMethod("reconcileAttachmentLifecycle").apply { isAccessible = true }
                val relayId = UUID.randomUUID()

                suspend fun awaitReply(channel: Int): String = grid.awaitState(timeoutMs = 5_000L, what = "reply on channel $channel") { g ->
                    g.chatMessagesWithChannel.firstOrNull { it.first == channel }?.second
                }

                // 1. Mixed folder: 1 known-point (recordAttach) + 2 unknown-point (recordBatchPendingAttach).
                session.rlvaCofSyncTimeoutMs = 5_000L
                grid.sendOwnerSay(relayId, "Relay", "@attachover:Outfits/Mixed=force,getinvworn:Outfits=301")
                kotlinx.coroutines.withTimeout(5_000L) { enteredSync.await() }

                assertTrue("knownPtId must be guarded during RLVa COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(knownPtId))
                assertTrue("batchUnknown1Id must be guarded during RLVa COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(batchUnknown1Id))
                assertTrue("batchUnknown2Id must be guarded during RLVa COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(batchUnknown2Id))

                // Simulate simulator Attached events arriving before batch COF sync completes.
                session.scene.putForTest(app.linkpoint.core.scene.SimObject(localId = 901L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 5, attachItemId = knownPtId))
                session.scene.putForTest(app.linkpoint.core.scene.SimObject(localId = 902L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 6, attachItemId = batchUnknown1Id))
                session.scene.putForTest(app.linkpoint.core.scene.SimObject(localId = 903L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 7, attachItemId = batchUnknown2Id))
                val _ = reconcileMethod.invoke(session)

                val _ = releaseSync.complete(Unit)
                val _ = awaitReply(301)

                assertEquals("No duplicate per-attachment syncAddItems should be enqueued for mixed RLVa attach", 1, createLinksBatches.size)
                assertFalse("knownPtId guard must clear on completion", session.attachmentStateReconciler.isPendingOptimisticCofAdd(knownPtId))
                assertFalse("batchUnknown1Id guard must clear on completion", session.attachmentStateReconciler.isPendingOptimisticCofAdd(batchUnknown1Id))
                assertFalse("batchUnknown2Id guard must clear on completion", session.attachmentStateReconciler.isPendingOptimisticCofAdd(batchUnknown2Id))

                // 2. Single unknown-point attachment (recordAttach single branch).
                createLinksBatches.clear()
                enteredSync = kotlinx.coroutines.CompletableDeferred()
                releaseSync = kotlinx.coroutines.CompletableDeferred()
                grid.sendOwnerSay(relayId, "Relay", "@attachover:Outfits/Single=force,getinvworn:Outfits=302")
                kotlinx.coroutines.withTimeout(5_000L) { enteredSync.await() }

                assertTrue("singleUnknownId must be guarded during RLVa COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(singleUnknownId))
                session.scene.putForTest(app.linkpoint.core.scene.SimObject(localId = 904L, fullId = UUID.randomUUID(), parentId = selfLocalId, attachmentPoint = 8, attachItemId = singleUnknownId))
                val _ = reconcileMethod.invoke(session)

                val _ = releaseSync.complete(Unit)
                val _ = awaitReply(302)

                assertEquals("No duplicate syncAddItems should be enqueued for single unknown-point RLVa attach", 1, createLinksBatches.size)
                assertFalse("singleUnknownId guard must clear on completion", session.attachmentStateReconciler.isPendingOptimisticCofAdd(singleUnknownId))

                // 3. Error path: COF sync throws -> guard must still be cleared.
                enteredSync = kotlinx.coroutines.CompletableDeferred()
                releaseSync = kotlinx.coroutines.CompletableDeferred()
                failSync = true
                grid.sendOwnerSay(relayId, "Relay", "@attachover:Outfits/Err=force,getinvworn:Outfits=303")
                kotlinx.coroutines.withTimeout(5_000L) { enteredSync.await() }
                assertTrue("errorItemId must be guarded during RLVa COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(errorItemId))
                val _ = releaseSync.complete(Unit)
                val _ = awaitReply(303)
                assertFalse("errorItemId guard must clear after COF sync error", session.attachmentStateReconciler.isPendingOptimisticCofAdd(errorItemId))

                // 4. Timeout path: COF sync exceeds rlvaCofSyncTimeoutMs -> guard must still be cleared.
                enteredSync = kotlinx.coroutines.CompletableDeferred()
                failSync = false
                hangSync = true
                session.rlvaCofSyncTimeoutMs = 150L
                grid.sendOwnerSay(relayId, "Relay", "@attachover:Outfits/Timeout=force,getinvworn:Outfits=304")
                kotlinx.coroutines.withTimeout(5_000L) { enteredSync.await() }
                assertTrue("timeoutItemId must be guarded during RLVa COF sync", session.attachmentStateReconciler.isPendingOptimisticCofAdd(timeoutItemId))
                val _ = awaitReply(304)
                assertFalse("timeoutItemId guard must clear after rlvaCofSyncTimeoutMs timeout", session.attachmentStateReconciler.isPendingOptimisticCofAdd(timeoutItemId))

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }
}
