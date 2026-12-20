package app.linkpoint.viewer.ui

import android.content.SharedPreferences
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.RlvaEngine
import app.linkpoint.core.tools.RlvaOwnerVerificationMode
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verifies that UI screens, renderers, and drawers wire RLVa enforcement gates
 * (`@showinv`, `@showworldmap`, `@tplure`, `@fartouch`, `@shownames`, `@showloc`,
 * `@setenv`, `@camdistmin`/`@camdistmax`, `@setsphere`) while keeping emergency
 * release controls in [RlvaAuditSheet] unobstructed.
 */
class RlvaUiGatesTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `screens and drawers enforce rlva gates without hiding emergency release controls`() {
        val infoScreens = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")
        assertTrue("InventoryScreen must check canOpenInventory()", infoScreens.contains("canOpenInventory()"))
        assertTrue("InventoryScreen must render RlvaLockedScreenPlaceholder", infoScreens.contains("RlvaLockedScreenPlaceholder"))
        assertTrue("InventoryScreen must expose inventory_rlva_locked tag", infoScreens.contains("inventory_rlva_locked"))

        val systemDialogHost = readAppSource("app/linkpoint/viewer/ui/SystemDialogSheetHost.kt")
        assertTrue("OfferSheetContent must check canAcceptTeleportLure", systemDialogHost.contains("canAcceptTeleportLure("))
        assertTrue("OfferSheetContent must respect canShowNames()", systemDialogHost.contains("canShowNames()"))

        val mapScreen = readAppSource("app/linkpoint/viewer/ui/MapScreen.kt")
        assertTrue("MapScreen must check canOpenWorldMap()", mapScreen.contains("canOpenWorldMap()"))
        assertTrue("MapScreen must render RlvaLockedScreenPlaceholder", mapScreen.contains("RlvaLockedScreenPlaceholder"))
        assertTrue("MapScreen must check canShowLocation()", mapScreen.contains("canShowLocation()"))

        val worldScreen = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue("WorldScreen quick-touch must check queryRlvaTouchReach(", worldScreen.contains("queryRlvaTouchReach("))
        assertTrue("WorldScreen quick-touch must check queryRlvaSitReach(", "queryRlvaSitReach(" in worldScreen)
        assertTrue("WorldScreen must check canAlwaysRun()", worldScreen.contains("canAlwaysRun()"))
        assertTrue("WorldScreen must check canTempRun()", worldScreen.contains("canTempRun()"))
        assertTrue("WorldScreen must check canSitGround()", worldScreen.contains("canSitGround()"))
        assertTrue("WorldScreen must render rlva_vision_sphere_overlay", worldScreen.contains("rlva_vision_sphere_overlay"))
        assertTrue("WorldScreen must observe rlvaVisionSphere", worldScreen.contains("rlvaVisionSphere"))

        val actionSheet = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        assertTrue("WorldActionSheet must check queryRlvaTouchReach(", actionSheet.contains("queryRlvaTouchReach("))
        assertTrue("WorldActionSheet must check queryRlvaSitReach(", actionSheet.contains("queryRlvaSitReach("))
        assertTrue("WorldActionSheet must check canShowNames()", actionSheet.contains("canShowNames()"))

        val phototools = readAppSource("app/linkpoint/viewer/ui/PhototoolsDrawer.kt")
        assertTrue("PhototoolsDrawer must check canSetEnvironment()", phototools.contains("canSetEnvironment()"))
        assertTrue("PhototoolsDrawer must expose phototools_rlva_env_locked tag", phototools.contains("phototools_rlva_env_locked"))

        val peopleScreens = readAppSource("app/linkpoint/viewer/ui/PeopleScreens.kt")
        assertTrue("PeopleScreens must check canShowNames()", peopleScreens.contains("canShowNames()"))
        assertTrue("PeopleScreens must check canShowLocation()", peopleScreens.contains("canShowLocation()"))

        val root = readAppSource("app/linkpoint/viewer/ui/Root.kt")
        assertTrue("Root must check canShowLocation()", root.contains("canShowLocation()"))

        val socialRlva = readAppSource("app/linkpoint/viewer/ui/SocialAndRlvaUi.kt")
        assertTrue("RlvaAuditSheet must surface canAlwaysRun()", socialRlva.contains("canAlwaysRun()"))
        assertTrue("RlvaAuditSheet must surface canTempRun()", socialRlva.contains("canTempRun()"))
        assertTrue("RlvaAuditSheet must surface canSitGround()", socialRlva.contains("canSitGround()"))
        assertTrue("RlvaAuditSheet must surface maxSitDistanceMeters()", socialRlva.contains("maxSitDistanceMeters()"))
        assertTrue("RlvaAuditSheet must surface canUnlockCamera()", "canUnlockCamera()" in socialRlva)
        assertTrue("RlvaAuditSheet must display Camera locked summary", "social_rlva_flag_camera_locked" in socialRlva)
        assertTrue("RlvaAuditSheet must always retain emergency clear chip", socialRlva.contains("rlva_emergency_clear"))
        assertTrue("RlvaAuditSheet must always retain disable RLVa chip", socialRlva.contains("rlva_disable_button"))

        val filamentRenderer = readAppSource("app/linkpoint/viewer/world/WorldRenderer.kt")
        assertTrue("WorldRenderer must apply RLVa min/max distance limits", filamentRenderer.contains("applyDistanceLimits("))
        assertTrue("WorldRenderer must propagate RLVa canUnlockCamera()", "canUnlockCamera()" in filamentRenderer)

        val glesRenderer = readAppSource("app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        assertTrue("GlesWorldRenderer must apply RLVa min/max distance limits", glesRenderer.contains("applyDistanceLimits("))
        assertTrue("GlesWorldRenderer must propagate RLVa canUnlockCamera()", "canUnlockCamera()" in glesRenderer)
    }

    @Test
    fun `more screens exposes rlva owner verification mode and trusted owners controls`() {
        val moreScreens = readAppSource("app/linkpoint/viewer/ui/SettingsScreen.kt")
        assertTrue("MoreScreens must expose OWNER_ONLY selector chip", moreScreens.contains("settings_rlva_mode_owner_only"))
        assertTrue("MoreScreens must expose TRUSTED_OWNERS selector chip", moreScreens.contains("settings_rlva_mode_trusted_owners"))
        assertTrue("MoreScreens must expose ALLOW_ALL selector chip", moreScreens.contains("settings_rlva_mode_allow_all"))
        assertTrue("MoreScreens must expose trusted owner UUID input", moreScreens.contains("settings_rlva_trusted_owner_input"))
        assertTrue("MoreScreens must expose trusted owner add button", moreScreens.contains("settings_rlva_trusted_owner_add"))
    }

    @Test
    fun `prefs defaults rlva owner verification to owner only and persists mode and trusted owners`() {
        val map = LinkedHashMap<String, Any?>()
        val prefs = Prefs(
            object : SharedPreferences {
                override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
                override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
                override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
                override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
                override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
                override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
                override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
                override fun contains(key: String?): Boolean = map.containsKey(key)
                override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
                override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                    private val pending = LinkedHashMap<String, Any?>()
                    private val removals = LinkedHashSet<String>()
                    private var clearAll = false
                    override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                    override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
                    override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
                    override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
                    override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
                    override fun remove(key: String?) = apply { if (key != null) removals += key }
                    override fun clear() = apply { clearAll = true }
                    override fun commit(): Boolean {
                        apply()
                        return true
                    }
                    override fun apply() {
                        if (clearAll) map.clear()
                        for (k in removals) map.remove(k)
                        for ((k, v) in pending) {
                            if (v == null) map.remove(k) else map[k] = v
                        }
                    }
                }
            },
        )

        assertEquals(RlvaOwnerVerificationMode.OWNER_ONLY, prefs.rlvaOwnerVerificationMode)
        assertTrue(prefs.loadRlvaTrustedOwners().isEmpty())

        prefs.rlvaOwnerVerificationMode = RlvaOwnerVerificationMode.TRUSTED_OWNERS
        assertEquals(RlvaOwnerVerificationMode.TRUSTED_OWNERS, prefs.rlvaOwnerVerificationMode)

        val ownerA = UUID.randomUUID()
        val ownerB = UUID.randomUUID()
        prefs.saveRlvaTrustedOwners(setOf(ownerA, ownerB, RlvaEngine.NULL_UUID))
        assertEquals(setOf(ownerA, ownerB), prefs.loadRlvaTrustedOwners())

        prefs.rlvaOwnerVerificationMode = RlvaOwnerVerificationMode.ALLOW_ALL
        assertEquals(RlvaOwnerVerificationMode.ALLOW_ALL, prefs.rlvaOwnerVerificationMode)
    }

    @Test
    fun `vision sphere overlay alpha and camera distance restore cleanly when rlva is cleared`() {
        val rlva = RlvaEngine(enabled = true)
        val rig = CameraRig()
        val objId = UUID.randomUUID()

        rlva.processCommand(
            objId,
            "Blindfold",
            "@camdistmin:1.5=n,camdistmax:3.0=n,camunlock=n,setsphere=n,setsphere_distmin:0.5=force,setsphere_distmax:3.0=force,setsphere_valuemax:0.9=force",
        )
        rig.focusOn(Vec3(10f, 10f, 20f))
        assertEquals(CameraMode.FOCUS, rig.mode)
        rig.applyDistanceLimits(
            minMeters = rlva.minCameraDistanceMeters(),
            maxMeters = rlva.maxCameraDistanceMeters(),
            allowCameraUnlock = rlva.canUnlockCamera(),
        )
        assertEquals(CameraMode.ORBIT, rig.mode)
        assertFalse(rlva.canUnlockCamera())
        assertEquals(3.0f, rig.distance, 1e-3f)
        assertTrue(rlva.visionSphereState().active)
        assertTrue(rlva.visionSphereState().computeOverlayAlpha(rig.distance) > 0.8f)

        rlva.clearAll()
        rig.applyDistanceLimits(
            minMeters = rlva.minCameraDistanceMeters(),
            maxMeters = rlva.maxCameraDistanceMeters(),
            allowCameraUnlock = rlva.canUnlockCamera(),
        )
        assertTrue(rlva.canUnlockCamera())
        assertFalse(rlva.visionSphereState().active)
        assertEquals(0f, rlva.visionSphereState().computeOverlayAlpha(rig.distance), 1e-3f)
        rig.zoom(5.0f)
        assertEquals(8.0f, rig.distance, 1e-3f)
        rig.focusOn(Vec3(10f, 10f, 20f))
        assertEquals(CameraMode.FOCUS, rig.mode)
    }

    private class ReachLoopbackSim(
        val agent: UUID = UUID(0x7700_0001L, 1L),
        val startPos: Vec3 = Vec3(128f, 128f, 25f),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 100 }
        private val seq = AtomicInteger(0)
        private val running = AtomicBoolean(true)
        private val thread = Thread({
            val buf = ByteArray(4096)
            while (running.get()) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: Exception) {
                    continue
                }
                val from = dp.socketAddress as InetSocketAddress
                val pkt = PacketCodec.decode(dp.data, dp.length)
                when (pkt.messageId) {
                    Msg.CompleteAgentMovement -> {
                        val body = WireWriter()
                            .uuid(agent)
                            .uuid(UUID(0, 0))
                            .u64(0L)
                            .u32(0)
                            .vec3(startPos.x, startPos.y, startPos.z)
                            .vec3(1f, 0f, 0f)
                            .toByteArray()
                        send(from, Outgoing(Msg.AgentMovementComplete, body, reliable = true))
                    }

                    Msg.LogoutRequest -> {
                        val body = WireWriter()
                            .uuid(agent)
                            .uuid(UUID(0, 0))
                            .u8(0)
                            .toByteArray()
                        send(from, Outgoing(Msg.LogoutReply, body, reliable = true))
                    }
                }
            }
        }, "rlva-reach-sim").apply {
            isDaemon = true
            start()
        }

        private fun send(to: InetSocketAddress, msg: Outgoing) {
            val flags = if (msg.reliable) PacketFlags.RELIABLE else 0
            val bytes = PacketCodec.encode(seq.incrementAndGet(), flags, msg.id, msg.body)
            socket.send(DatagramPacket(bytes, bytes.size, to))
        }

        override fun close() {
            running.set(false)
            socket.close()
            thread.join(500)
        }
    }

    @Test
    fun `centralized rlva reach queries separate third person orbit from alt-cam and exempt self-attachments`() = runBlocking {
        ReachLoopbackSim().use { sim ->
            val noHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ) = HttpResponse(404, ByteArray(0))
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(
                    LoginResult(
                        agentId = sim.agent.toString(),
                        sessionId = UUID.randomUUID().toString(),
                        secureSessionId = "",
                        circuitCode = 19,
                        simIp = "127.0.0.1",
                        simPort = sim.socket.localPort,
                        seedCapability = "",
                        firstName = "Rlva",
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
                assertEquals(ConnectionState.CONNECTED, session.state.value)
                session.setRlvaEnabled(true)
                val _ = session.rlva.processCommand(UUID(0x8800_0001L, 1L), "Collar", "@fartouch=n,sittp=n")

                val selfAvatar = SimObject(
                    localId = 50L,
                    fullId = sim.agent,
                    pcode = PCode.AVATAR,
                    position = sim.startPos,
                )
                val nearChairId = UUID(0x8800_0002L, 1L)
                val nearChair = SimObject(
                    localId = 51L,
                    fullId = nearChairId,
                    position = Vec3(sim.startPos.x + 1.0f, sim.startPos.y, sim.startPos.z),
                )
                val farChairId = UUID(0x8800_0003L, 1L)
                val farChair = SimObject(
                    localId = 52L,
                    fullId = farChairId,
                    position = Vec3(sim.startPos.x + 10.0f, sim.startPos.y, sim.startPos.z),
                )
                val wornAttachment = SimObject(
                    localId = 53L,
                    fullId = UUID(0x8800_0004L, 1L),
                    parentId = selfAvatar.localId,
                    attachmentPoint = 1, // Chest
                    position = Vec3.ZERO,
                )
                val hudAttachment = SimObject(
                    localId = 54L,
                    fullId = UUID(0x8800_0005L, 1L),
                    parentId = selfAvatar.localId,
                    attachmentPoint = 35, // HUD Center
                    position = Vec3.ZERO,
                )
                for (obj in listOf(selfAvatar, nearChair, farChair, wornAttachment, hudAttachment)) {
                    session.scene.putForTest(obj)
                }

                // Default 3rd-person orbit camera sits 7.5 m behind avatar, but nearChair is 1.0 m from avatar.
                assertEquals(7.5f, CameraRig.DEFAULT_DISTANCE, 1e-3f)
                assertTrue(session.queryRlvaTouchReach(nearChair.localId, nearChair.position).allowed)
                assertTrue(session.queryRlvaSitReach(nearChairId).allowed)

                // Alt-cammed distant object (10.0 m from avatar) is blocked for both touch and sit.
                val farTouch = session.queryRlvaTouchReach(farChair.localId, farChair.position)
                assertTrue(farTouch.blockedByRlva)
                assertEquals(1.5f, farTouch.maxDistanceMeters ?: -1f, 1e-3f)
                val farSit = session.queryRlvaSitReach(farChairId)
                assertTrue(farSit.blockedByDistance)
                assertEquals(1.5f, farSit.maxDistanceMeters ?: -1f, 1e-3f)

                // Self-attached worn objects and HUDs remain touchable under @fartouch=n.
                val wornTouch = session.queryRlvaTouchReach(wornAttachment.localId, Vec3(200f, 200f, 25f))
                assertTrue(wornTouch.allowed)
                assertTrue(wornTouch.exemptAsHudOrSelfAttachment)
                val hudTouch = session.queryRlvaTouchReach(hudAttachment.localId, Vec3(200f, 200f, 25f))
                assertTrue(hudTouch.allowed)
                assertTrue(hudTouch.exemptAsHudOrSelfAttachment)

                // Quantized quarter-meter position suppresses sub-decimeter jitter and reacts to 0.25 m movement.
                assertEquals(
                    quantizePositionQuarterMeter(Vec3(128.05f, 128.02f, 25.01f)),
                    quantizePositionQuarterMeter(Vec3(128.19f, 128.12f, 25.10f)),
                )
                assertFalse(
                    quantizePositionQuarterMeter(Vec3(128.05f, 128f, 25f)) ==
                        quantizePositionQuarterMeter(Vec3(128.35f, 128f, 25f)),
                )

                session.logout()
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `rlva rez and share gates enforce restrictions and honor per-resident share exceptions`() {
        val controller = UUID.fromString("aaaa0000-0000-4000-8000-000000000099")
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val exemptRecipient = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val blockedRecipient = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val rootId = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val folderId = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val itemId = UUID.fromString("66666666-6666-4666-8666-666666666666")

        val engine = RlvaEngine(enabled = true)
        val _ = engine.processCommand(controller, "Collar", "@rez=n,share=n,share:$exemptRecipient=add")

        // Rez is blocked, global share still has an exempt resident, and per-recipient share distinguishes exempt vs blocked
        assertFalse(engine.canRez())
        assertTrue(engine.canShareWithAnyResident())
        assertTrue(engine.canShare(exemptRecipient))
        assertFalse(engine.canShare(blockedRecipient))

        val item = app.linkpoint.core.model.InventoryItem(
            id = itemId,
            parentId = folderId,
            name = "Gift Box",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = app.linkpoint.core.model.InventoryItem.PERM_COPY or app.linkpoint.core.model.InventoryItem.PERM_TRANSFER,
        )
        val state = app.linkpoint.core.model.InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to app.linkpoint.core.model.InventoryFolder(rootId, null, "My Inventory", 8, 1),
                folderId to app.linkpoint.core.model.InventoryFolder(folderId, rootId, "Gifts", -1, 1),
            ),
            items = mapOf(folderId to listOf(item)),
            loaded = setOf(rootId, folderId),
        )

        // Inventory action sheet keeps Share enabled when an exception exists, while Rez stays disabled
        val capsWithException = InventoryActionLogic.capabilitiesFor(
            state = state,
            target = InventoryTarget.Item(item),
            rlvaAllowsRez = engine.canRez(),
            rlvaAllowsShare = engine.canShareWithAnyResident(),
        )
        assertFalse(capsWithException.canRez)
        assertTrue(capsWithException.canShare)

        // Share picker allows exempt recipient and blocks non-exempt recipient
        assertTrue(
            InventorySharePickerLogic.canOpenForRecipient(
                isConnected = true,
                selfId = selfId,
                recipientId = exemptRecipient,
                rlvaAllowsShare = engine.canShare(exemptRecipient),
            ),
        )
        assertFalse(
            InventorySharePickerLogic.canOpenForRecipient(
                isConnected = true,
                selfId = selfId,
                recipientId = blockedRecipient,
                rlvaAllowsShare = engine.canShare(blockedRecipient),
            ),
        )

        // Chat drag-and-drop honors per-recipient @share:<uuid>=add exception
        val payload = InventoryDragPayload(
            itemId = item.id,
            name = item.name,
            assetType = item.assetType,
        )
        val exemptDrop = CockpitDropRouter.resolveChatDropAction(
            payload = payload,
            inv = state,
            isConnected = true,
            activeImRecipient = exemptRecipient to "Exempt Friend",
            selfId = selfId,
            rlvaEnabled = true,
            rlvaAllowsShare = engine.canShare(exemptRecipient),
        )
        assertTrue("Expected exempt recipient drop to be allowed, got $exemptDrop", exemptDrop is ChatDropAction.ShareItemWithImRecipient)

        val blockedDrop = CockpitDropRouter.resolveChatDropAction(
            payload = payload,
            inv = state,
            isConnected = true,
            activeImRecipient = blockedRecipient to "Blocked Friend",
            selfId = selfId,
            rlvaEnabled = true,
            rlvaAllowsShare = engine.canShare(blockedRecipient),
        )
        assertTrue("Expected non-exempt recipient drop to be rejected, got $blockedDrop", blockedDrop is ChatDropAction.Rejected)
        assertEquals(CockpitDropRouter.RLVA_SHARE_RESTRICTED_REASON, (blockedDrop as ChatDropAction.Rejected).reason)
    }
}
