package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.InMemoryNotificationStore
import app.linkpoint.core.model.LoadUrlValidationResult
import app.linkpoint.core.model.LoadUrlValidator
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationCodec
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationOfferSubtype
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.ChatType
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.ImDialog
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.SimEvent
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class NotificationCenterAndLoadUrlTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun alertMessageBody(message: String, extras: List<Pair<String, String>> = emptyList()): ByteArray {
        val w = WireWriter().str1(message).u8(extras.size)
        for ((k, v) in extras) w.str1(k).str1(v)
        return w.toByteArray()
    }

    private fun agentAlertMessageBody(agentId: UUID, modal: Boolean, message: String): ByteArray = WireWriter().uuid(agentId).bool(modal).str1(message).toByteArray()

    private fun loadUrlBody(
        objectName: String,
        objectId: UUID,
        ownerId: UUID,
        ownerIsGroup: Boolean,
        message: String,
        url: String,
    ): ByteArray = WireWriter()
        .str1(objectName)
        .uuid(objectId)
        .uuid(ownerId)
        .bool(ownerIsGroup)
        .str1(message)
        .str1(url)
        .toByteArray()

    private fun imBody(
        fromAgentId: UUID,
        fromGroup: Boolean = false,
        toAgentId: UUID = UUID.randomUUID(),
        dialog: Int,
        sessionId: UUID = UUID.randomUUID(),
        fromName: String,
        message: String,
        binaryBucket: ByteArray = ByteArray(0),
    ): ByteArray = WireWriter()
        .uuid(fromAgentId)
        .uuid(UUID.randomUUID()) // SessionID in AgentData
        .bool(fromGroup)
        .uuid(toAgentId)
        .u32(0) // ParentEstateID
        .uuid(UUID.randomUUID()) // RegionID
        .vec3(128f, 128f, 25f) // Position
        .u8(0) // Offline
        .u8(dialog)
        .uuid(sessionId)
        .u32(1_700_000_000L) // Timestamp
        .str1(fromName)
        .str2(message)
        .bin2(binaryBucket)
        .toByteArray()

    private fun scriptQuestionBody(
        taskId: UUID,
        itemId: UUID,
        objectName: String,
        objectOwner: String,
        questions: Int,
    ): ByteArray = WireWriter()
        .uuid(taskId)
        .uuid(itemId)
        .str1(objectName)
        .str1(objectOwner)
        .s32(questions)
        .toByteArray()

    // ---- 1. Wire IDs and protocol decoders ------------------------------------------------------

    @Test
    fun wireNumbersAndDecodersParseAlertsLoadUrlAndImDialogs() {
        assertEquals((0xFFFF0000L or 134L).toInt(), Msg.AlertMessage)
        assertEquals((0xFFFF0000L or 135L).toInt(), Msg.AgentAlertMessage)
        assertEquals((0xFFFF0000L or 194L).toInt(), Msg.LoadURL)
        assertEquals(1, ImDialog.MESSAGE_BOX)
        assertEquals(26, ImDialog.TELEPORT_REQUEST)
        assertEquals(28, ImDialog.GOTO_URL)
        assertEquals(31, ImDialog.FROM_TASK_AS_ALERT)

        val alert = Messages.parse(
            Msg.AlertMessage,
            alertMessageBody("Region restarts in 5 minutes.", listOf("Template" to "Restart")),
        ) as Incoming.AlertMessage
        assertEquals("Region restarts in 5 minutes.", alert.message)
        assertEquals(listOf("Template" to "Restart"), alert.extraParams)

        val agentId = UUID.randomUUID()
        val agentAlert = Messages.parse(
            Msg.AgentAlertMessage,
            agentAlertMessageBody(agentId, modal = true, message = "Parcel is full."),
        ) as Incoming.AgentAlertMessage
        assertEquals(agentId, agentAlert.agentId)
        assertTrue(agentAlert.modal)
        assertEquals("Parcel is full.", agentAlert.message)

        val objId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val loadUrl = Messages.parse(
            Msg.LoadURL,
            loadUrlBody(
                objectName = "Redelivery Terminal",
                objectId = objId,
                ownerId = ownerId,
                ownerIsGroup = false,
                message = "Open your redelivery page",
                url = "https://marketplace.secondlife.com/orders",
            ),
        ) as Incoming.LoadURL
        assertEquals("Redelivery Terminal", loadUrl.objectName)
        assertEquals(objId, loadUrl.objectId)
        assertEquals(ownerId, loadUrl.ownerId)
        assertFalse(loadUrl.ownerIsGroup)
        assertEquals("Open your redelivery page", loadUrl.message)
        assertEquals("https://marketplace.secondlife.com/orders", loadUrl.url)

        val gotoIm = Messages.parse(
            Msg.ImprovedInstantMessage,
            imBody(
                fromAgentId = objId,
                dialog = ImDialog.GOTO_URL,
                fromName = "Kiosk",
                message = "Check store info",
                binaryBucket = "https://example.com/shop\u0000".toByteArray(Charsets.UTF_8),
            ),
        ) as Incoming.InstantMessage
        assertEquals(ImDialog.GOTO_URL, gotoIm.dialog)
        assertEquals("Check store info" to "https://example.com/shop", Messages.parseGotoUrlPayload(gotoIm.message, gotoIm.binaryBucket))
    }

    // ---- 2. LoadURL scheme and host validation --------------------------------------------------

    @Test
    fun loadUrlValidatorAllowsOnlyHttpAndHttpsWithHost() {
        val https = LoadUrlValidator.validate("https://marketplace.secondlife.com/orders?id=42")
        assertTrue(https is LoadUrlValidationResult.Valid)
        https as LoadUrlValidationResult.Valid
        assertEquals("https", https.scheme)
        assertEquals("marketplace.secondlife.com", https.host)

        val http = LoadUrlValidator.validate("http://example.org/help")
        assertTrue(http is LoadUrlValidationResult.Valid)
        assertEquals("example.org", (http as LoadUrlValidationResult.Valid).host)

        for (unsafe in listOf(
            "",
            "   ",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,<script>alert(1)</script>",
            "intent://scan/#Intent;scheme=zxing;end",
            "secondlife://Ahern/128/128/25",
            "https:///no-host",
            "https://bad host.example.com",
        )) {
            assertTrue("Expected $unsafe to be rejected", LoadUrlValidator.validate(unsafe) is LoadUrlValidationResult.Rejected)
        }
    }

    // ---- 3. ScriptPermissionPrompt bitmasks & caution flags -------------------------------------

    @Test
    fun scriptPermissionBitmasksAndCautionFlagsMatchCanonicalSpec() {
        val task = UUID.randomUUID()
        val item = UUID.randomUUID()

        val links = ScriptPermissionPrompt(task, item, "Linker", "Owner", 0x0080)
        assertEquals(listOf("Change Links"), links.permissionLabels)
        assertFalse(links.requiresCaution)

        val overrideAnims = ScriptPermissionPrompt(task, item, "AO", "Owner", 0x8000)
        assertEquals(listOf("Override Animations"), overrideAnims.permissionLabels)
        assertFalse(overrideAnims.requiresCaution)

        val returnObjs = ScriptPermissionPrompt(task, item, "Cleaner", "Owner", 0x10000)
        assertEquals(listOf("Return Objects"), returnObjs.permissionLabels)
        assertFalse(returnObjs.requiresCaution)

        val debit = ScriptPermissionPrompt(task, item, "Prize Chair", "Vex Resident", 0x0002)
        assertEquals(listOf("Debit L$"), debit.permissionLabels)
        assertTrue(debit.requiresCaution)
        assertTrue(debit.isDebitRequest)

        val elevated = ScriptPermissionPrompt(task, item, "Vault", "Vex Resident", 0x80000)
        assertTrue(elevated.requiresCaution)
        assertFalse(elevated.isDebitRequest)
    }

    // ---- 4. Typing events never create PendingOffer.Friend --------------------------------------

    @Test
    fun typingStartAndStopUpdateTypingPeersWithoutCreatingFriendOffers() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(login(sim))

            val peerId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(fromAgentId = peerId, dialog = ImDialog.TYPING_START, fromName = "Ariadne Vale", message = ""),
                    true,
                ),
            )
            val _ = session.typingPeers.awaitState(what = "typingPeers contains peerId") { peerId in it }
            assertTrue("TYPING_START must never create PendingOffer.Friend", session.offers.value.none { it is PendingOffer.Friend })

            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(fromAgentId = peerId, dialog = ImDialog.TYPING_STOP, fromName = "Ariadne Vale", message = ""),
                    true,
                ),
            )
            val _ = session.typingPeers.awaitState(what = "typingPeers excludes peerId") { peerId !in it }
            assertTrue(session.offers.value.isEmpty())

            session.logout()
            sc.cancel()
        }
    }

    // ---- 5. EventQueueGet + UDP alerts, LoadURL, and IM_GOTO_URL create actionable cards --------

    @Test
    fun udpAndEventQueueAlertsAndLoadUrlPopulateNotificationCenter() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(login(sim))

            val kioskId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.LoadURL,
                    loadUrlBody("Redelivery Terminal", kioskId, UUID.randomUUID(), false, "Grab your items", "https://marketplace.secondlife.com/orders"),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.AlertMessage,
                    alertMessageBody("Region restarts in 5 minutes."),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.AgentAlertMessage,
                    agentAlertMessageBody(sim.agent, modal = true, message = "Your attachment was detached."),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        fromAgentId = UUID.randomUUID(),
                        dialog = ImDialog.GOTO_URL,
                        fromName = "Info Kiosk",
                        message = "Visit docs",
                        binaryBucket = "https://wiki.secondlife.com/wiki/Main_Page\u0000".toByteArray(Charsets.UTF_8),
                    ),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(fromAgentId = UUID.randomUUID(), dialog = ImDialog.MESSAGE_BOX, fromName = "Estate", message = "Welcome to the estate."),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(fromAgentId = UUID.randomUUID(), dialog = ImDialog.FROM_TASK_AS_ALERT, fromName = "Security Orb", message = "Please leave parcel."),
                    true,
                ),
            )

            // Also deliver EventQueueGet payloads directly via onEvent
            session.onEvent(SimEvent("AlertMessage", mapOf("AlertData" to listOf(mapOf("Message" to "EQ Alert")))))
            session.onEvent(SimEvent("AgentAlertMessage", mapOf("AlertData" to listOf(mapOf("Message" to "EQ Agent Alert", "Modal" to true)))))
            session.onEvent(
                SimEvent(
                    "LoadURL",
                    mapOf(
                        "Data" to listOf(
                            mapOf(
                                "ObjectName" to "EQ Kiosk",
                                "ObjectID" to UUID.randomUUID(),
                                "OwnerID" to UUID.randomUUID(),
                                "OwnerIsGroup" to false,
                                "Message" to "EQ Link",
                                "URL" to "https://secondlife.com/destinations",
                            ),
                        ),
                    ),
                ),
            )

            val list = session.notifications.awaitState(what = "9 notifications") { it.size >= 9 }
            assertEquals(3, list.count { it.kind == NotificationKind.WEB_LINK && it.category == NotificationCategory.LINKS })
            assertEquals(6, list.count { it.kind == NotificationKind.SIMULATOR_ALERT && it.category == NotificationCategory.ALERTS })
            assertTrue(list.any { it.host == "marketplace.secondlife.com" })
            assertTrue(list.any { it.host == "wiki.secondlife.com" })
            assertTrue(list.any { it.host == "secondlife.com" })
            assertTrue(list.any { it.body == "EQ Alert" })
            assertTrue(list.any { it.body == "EQ Agent Alert" && it.modal })

            session.logout()
            sc.cancel()
        }
    }

    // ---- 6. Script debit caution logs chat audit & resolves notification ------------------------

    @Test
    fun answeringDebitPermissionLogsNearbyChatAuditAndResolvesNotification() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(login(sim))

            val taskId = UUID.randomUUID()
            val itemId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(taskId, itemId, "Prize Chair", "Vex Resident", ScriptPermissionPrompt.PERM_DEBIT),
                    true,
                ),
            )

            val prompt = session.scriptPermissions.awaitStateValue(what = "scriptPermission prompt") { it.firstOrNull() }
            assertTrue(prompt.requiresCaution)
            val notif = session.notifications.awaitStateValue(what = "SCRIPT_PERMISSION notification") {
                it.firstOrNull { n -> n.kind == NotificationKind.SCRIPT_PERMISSION }
            }
            assertTrue(notif.requiresCaution)
            assertEquals(NotificationStatus.UNREAD, notif.status)

            session.answerScriptPermission(prompt, grant = false)

            assertTrue(session.scriptPermissions.value.isEmpty())
            val auditLine = session.chat.value.lastOrNull { it.kind == ChatKind.SYSTEM && it.text.contains("Script Security Audit") }
            assertNotNull("Expected nearby-chat security audit entry", auditLine)
            assertTrue(auditLine!!.text.contains("Denied"))
            assertTrue(auditLine.text.contains("Debit L$"))
            assertTrue(auditLine.text.contains("Prize Chair"))

            val resolved = session.notifications.value.first { it.id == notif.id }
            assertEquals(NotificationStatus.RESOLVED, resolved.status)
            assertEquals("Denied", resolved.resolutionSummary)

            session.logout()
            sc.cancel()
        }
    }

    // ---- 7. Persistence, dismissal, DND, Clear Read, 200-cap, and logout expiration ------------

    @Test
    fun notificationsPersistAcrossReconnectExpireSessionBoundAndRespectDismissalAndCap() = runBlocking {
        val store = InMemoryNotificationStore()
        FakeSim().use { sim ->
            val sc1 = scope()
            val session1 = ViewerSession(noHttp, sc1, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session1.connect(login(sim))

            session1.setDoNotDisturb(true)
            sim.inject(Outgoing(Msg.AlertMessage, alertMessageBody("Persistent alert 1"), true))
            sim.inject(
                Outgoing(
                    Msg.LoadURL,
                    loadUrlBody("Kiosk", UUID.randomUUID(), UUID.randomUUID(), false, "Open me", "https://example.com/page"),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(UUID.randomUUID(), UUID.randomUUID(), "Dance Ball", "Host", ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION),
                    true,
                ),
            )

            val _ = session1.notifications.awaitState(what = "3 notifications") { it.size == 3 }
            val alertId = session1.notifications.value.first { it.kind == NotificationKind.SIMULATOR_ALERT }.id
            session1.dismissNotification(alertId)
            assertEquals(NotificationStatus.DISMISSED, session1.notifications.value.first { it.id == alertId }.status)

            // Logout should expire active session-bound script permissions while preserving unread links & dismissed alerts.
            session1.logout()
            sc1.cancel()

            // Reconnect a brand new ViewerSession with the same agentId and shared store.
            val sc2 = scope()
            val session2 = ViewerSession(noHttp, sc2, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session2.connect(login(sim))

            assertTrue("Do Not Disturb should persist across reconnect", session2.doNotDisturb.value)
            val restored = session2.notifications.value
            assertEquals(3, restored.size)
            assertEquals(NotificationStatus.DISMISSED, restored.first { it.id == alertId }.status)
            assertEquals(NotificationStatus.UNREAD, restored.first { it.kind == NotificationKind.WEB_LINK }.status)
            assertEquals(NotificationStatus.EXPIRED, restored.first { it.kind == NotificationKind.SCRIPT_PERMISSION }.status)
            assertEquals(1, session2.unreadNotificationCount.value)

            // Clear Read removes dismissed & expired items while retaining unread items.
            session2.clearReadNotifications()
            assertEquals(1, session2.notifications.value.size)
            assertEquals(NotificationKind.WEB_LINK, session2.notifications.value.first().kind)

            session2.logout()
            sc2.cancel()
        }

        // Verify 200-item retention cap in NotificationCodec
        val many = (1..250).map { i ->
            NotificationRecord(
                id = "n:$i",
                category = NotificationCategory.ALERTS,
                kind = NotificationKind.SIMULATOR_ALERT,
                title = "Alert $i",
                timestampMs = i.toLong(),
            )
        }
        val encoded = NotificationCodec.encode(app.linkpoint.core.model.PersistedNotifications(items = many, doNotDisturb = true))
        val decoded = NotificationCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(NotificationCodec.MAX_HISTORY, decoded!!.items.size)
        assertTrue(decoded.doNotDisturb)
    }

    // ---- 8. Cross-account notificationsAgentId lifecycle guard ---------------------------------

    @Test
    fun failedConnectBetweenAgentIdAndRestoreDoesNotCorruptTargetAccountNotifications() = runBlocking {
        val store = InMemoryNotificationStore()
        val accountB = UUID.randomUUID()
        val accountBRecord = NotificationRecord(
            id = "b-alert-1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Account B Alert",
            body = "Must survive failed reconnect",
            timestampMs = 1000L,
        )
        store.save(
            accountB,
            app.linkpoint.core.model.PersistedNotifications(
                items = listOf(accountBRecord),
                doNotDisturb = true,
            ),
        )

        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val accountA = sim.agent

            session.connect(login(sim))
            session.setDoNotDisturb(true)
            sim.inject(Outgoing(Msg.AlertMessage, alertMessageBody("Account A Alert"), true))
            val _ = session.notifications.awaitState(what = "1 notification") { it.size == 1 }

            // Logout persists Account A and clears in-memory notification state + notificationsAgentId.
            session.logout()
            assertTrue(session.notifications.value.isEmpty())
            assertEquals(0, session.unreadNotificationCount.value)
            assertFalse(session.doNotDisturb.value)
            val persistedA = store.load(accountA)
            assertNotNull(persistedA)
            assertEquals(1, persistedA!!.items.size)
            assertTrue(persistedA.doNotDisturb)

            // Simulate a connect() for Account B that fails after setting agentId but before
            // restoreNotificationsForAgent() (invalid sessionId throws IllegalArgumentException).
            val failingLoginB = login(sim).copy(
                agentId = accountB.toString(),
                sessionId = "not-a-valid-uuid",
            )
            val result = runCatching { session.connect(failingLoginB) }
            assertTrue("Expected connect() with invalid sessionId to fail", result.isFailure)

            // Neither Account B's nor Account A's stored notifications may be overwritten.
            val persistedB = store.load(accountB)
            assertNotNull(persistedB)
            assertEquals(listOf(accountBRecord), persistedB!!.items)
            assertTrue(persistedB.doNotDisturb)

            val persistedAAfter = store.load(accountA)
            assertNotNull(persistedAAfter)
            assertEquals(1, persistedAAfter!!.items.size)
            assertEquals("Account A Alert", persistedAAfter.items.first().body)

            // Mutating DND while disconnected (notificationsAgentId == null) must not write to store.
            session.setDoNotDisturb(true)
            assertEquals(listOf(accountBRecord), store.load(accountB)!!.items)

            sc.cancel()
        }
    }

    @Test
    fun offerNotificationsPersistSubtypeAndDecodeLegacyJsonWithNullSubtype() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session.connect(login(sim))

            val friendOfferId = UUID.randomUUID()
            val invOfferId = UUID.randomUUID()
            val groupOfferId = UUID.randomUUID()
            val lureOfferId = UUID.randomUUID()
            val senderId = UUID.randomUUID()

            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(senderId, dialog = ImDialog.FRIENDSHIP_OFFERED, sessionId = friendOfferId, fromName = "Friend Pal", message = "Be friends?"),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        senderId,
                        dialog = ImDialog.INVENTORY_OFFERED,
                        sessionId = invOfferId,
                        fromName = "Gift Pal",
                        message = "Nice Hat",
                        binaryBucket = Messages.encodeInventoryOfferBucket(assetType = 6, objectId = UUID.randomUUID()),
                    ),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        UUID.randomUUID(),
                        dialog = ImDialog.GROUP_INVITATION,
                        sessionId = groupOfferId,
                        fromName = "Officer",
                        message = "Join Guild",
                    ),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(senderId, dialog = ImDialog.LURE_USER, sessionId = lureOfferId, fromName = "Guide", message = "TP here"),
                    true,
                ),
            )

            val _ = session.notifications.awaitState(what = "4 offer notifications") { it.size >= 4 }
            val byRef = session.notifications.value.associateBy { it.referenceId }
            assertEquals(NotificationOfferSubtype.FRIEND, byRef[friendOfferId.toString()]?.offerSubtype)
            assertEquals(NotificationOfferSubtype.INVENTORY, byRef[invOfferId.toString()]?.offerSubtype)
            assertEquals(NotificationOfferSubtype.GROUP_INVITATION, byRef[groupOfferId.toString()]?.offerSubtype)
            assertEquals(NotificationOfferSubtype.LURE, byRef[lureOfferId.toString()]?.offerSubtype)

            // Resolve offers so they become history items (no liveOffer) and verify codec round-trip.
            session.offers.value.toList().forEach { session.declineOffer(it) }
            val encoded = NotificationCodec.encode(
                app.linkpoint.core.model.PersistedNotifications(items = session.notifications.value),
            )
            val decoded = NotificationCodec.decode(encoded)
            assertNotNull(decoded)
            val decodedByRef = decoded!!.items.associateBy { it.referenceId }
            assertEquals(NotificationOfferSubtype.FRIEND, decodedByRef[friendOfferId.toString()]?.offerSubtype)
            assertEquals(NotificationOfferSubtype.INVENTORY, decodedByRef[invOfferId.toString()]?.offerSubtype)
            assertEquals(NotificationOfferSubtype.GROUP_INVITATION, decodedByRef[groupOfferId.toString()]?.offerSubtype)
            assertEquals(NotificationOfferSubtype.LURE, decodedByRef[lureOfferId.toString()]?.offerSubtype)

            // Legacy JSON without offerSubtype field must decode cleanly with offerSubtype = null.
            val legacyJson = """{"items":[{"id":"legacy_1","category":"ACTIONABLE","kind":"OFFER","title":"Inventory Offer","timestampMs":1234,"status":"RESOLVED"}],"doNotDisturb":false}"""
            val legacyDecoded = NotificationCodec.decode(legacyJson)
            assertNotNull(legacyDecoded)
            assertEquals(1, legacyDecoded!!.items.size)
            assertEquals(null, legacyDecoded.items.first().offerSubtype)

            session.logout()
            sc.cancel()
        }
    }

    // ---- 9. Read-state transitions: markNotificationRead, markAllNotificationsRead, Clear Read -

    @Test
    fun markNotificationReadAndMarkAllReadUpdateUnreadCountPersistAndEnableClearRead() = runBlocking {
        val store = InMemoryNotificationStore()
        FakeSim().use { sim ->
            val sc1 = scope()
            val session1 = ViewerSession(noHttp, sc1, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session1.connect(login(sim))

            sim.inject(Outgoing(Msg.AlertMessage, alertMessageBody("Alert one"), true))
            sim.inject(Outgoing(Msg.AlertMessage, alertMessageBody("Alert two"), true))
            sim.inject(
                Outgoing(
                    Msg.LoadURL,
                    loadUrlBody("Event Host", UUID.randomUUID(), UUID.randomUUID(), false, "Schedule", "https://events.example.org/schedule"),
                    true,
                ),
            )

            val _ = session1.notifications.awaitState(what = "3 notifications") { it.size == 3 }
            assertEquals(3, session1.unreadNotificationCount.value)
            assertTrue(session1.notifications.value.all { it.status == NotificationStatus.UNREAD })

            // Marking a single notification read decrements unreadNotificationCount and keeps it active.
            val linkItem = session1.notifications.value.first { it.kind == NotificationKind.WEB_LINK }
            session1.markNotificationRead(linkItem.id)
            assertEquals(2, session1.unreadNotificationCount.value)
            val updatedLink = session1.notifications.value.first { it.id == linkItem.id }
            assertEquals(NotificationStatus.READ, updatedLink.status)
            assertTrue("READ notifications must remain active and actionable", updatedLink.isActive)

            // Reconnecting with the same store preserves READ status and unread count.
            session1.logout()
            sc1.cancel()

            val sc2 = scope()
            val session2 = ViewerSession(noHttp, sc2, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            session2.connect(login(sim))

            assertEquals(3, session2.notifications.value.size)
            assertEquals(2, session2.unreadNotificationCount.value)
            assertEquals(NotificationStatus.READ, session2.notifications.value.first { it.id == linkItem.id }.status)

            // Clear Read removes the READ item while retaining remaining UNREAD alerts.
            session2.clearReadNotifications()
            assertEquals(2, session2.notifications.value.size)
            assertEquals(2, session2.unreadNotificationCount.value)
            assertTrue(session2.notifications.value.none { it.id == linkItem.id })

            // Dismissing one item and calling markAllNotificationsRead leaves DISMISSED status intact
            // and marks the remaining UNREAD alert as READ, clearing unreadNotificationCount to 0.
            val firstAlert = session2.notifications.value.first()
            val secondAlert = session2.notifications.value.last()
            session2.dismissNotification(firstAlert.id)
            assertEquals(1, session2.unreadNotificationCount.value)

            session2.markAllNotificationsRead()
            assertEquals(0, session2.unreadNotificationCount.value)
            assertEquals(NotificationStatus.DISMISSED, session2.notifications.value.first { it.id == firstAlert.id }.status)
            val readAlert = session2.notifications.value.first { it.id == secondAlert.id }
            assertEquals(NotificationStatus.READ, readAlert.status)
            assertTrue(readAlert.isActive)

            // Clear Read now removes both the READ alert and the DISMISSED alert.
            session2.clearReadNotifications()
            assertTrue(session2.notifications.value.isEmpty())
            assertEquals(0, session2.unreadNotificationCount.value)
            assertTrue(store.load(sim.agent)?.items?.isEmpty() == true)

            session2.logout()
            sc2.cancel()
        }
    }

    @Test
    fun liveNotificationsEmitForLiveAlertsAndLoadUrlWithoutReplayingRestoredHistory() = runBlocking {
        FakeSim().use { sim ->
            val store = InMemoryNotificationStore()
            // Pre-populate store with unread historical SIMULATOR_ALERT and WEB_LINK records.
            store.save(
                sim.agent,
                app.linkpoint.core.model.PersistedNotifications(
                    items = listOf(
                        NotificationRecord(
                            id = "hist_alert_1",
                            category = NotificationCategory.ALERTS,
                            kind = NotificationKind.SIMULATOR_ALERT,
                            title = "Simulator Alert",
                            body = "Historical region notice",
                            timestampMs = 1_000L,
                            status = NotificationStatus.UNREAD,
                            modal = true,
                        ),
                        NotificationRecord(
                            id = "hist_link_1",
                            category = NotificationCategory.LINKS,
                            kind = NotificationKind.WEB_LINK,
                            title = "Web Link Request",
                            subtitle = "Old Sign",
                            body = "Old link",
                            timestampMs = 900L,
                            status = NotificationStatus.UNREAD,
                            url = "https://example.com/old",
                            host = "example.com",
                        ),
                    ),
                    doNotDisturb = false,
                ),
            )

            val sc = scope()
            val session = ViewerSession(noHttp, sc, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val liveEvents = session.liveNotifications.recordIn(sc)

            session.connect(login(sim))
            // Restored history must populate session.notifications without emitting liveEvents.
            val _ = session.notifications.awaitState(what = "2 restored notifications") { it.size == 2 }
            delay(100)
            assertTrue("Restored notification history must not emit live events", liveEvents.value.isEmpty())

            // Inject live non-modal AlertMessage, modal AgentAlertMessage, IM MESSAGE_BOX,
            // IM FROM_TASK_AS_ALERT, LoadURL, and IM GOTO_URL.
            val objId = UUID.randomUUID()
            sim.inject(Outgoing(Msg.AlertMessage, alertMessageBody("Parcel entry: Welcome!"), true))
            sim.inject(Outgoing(Msg.AgentAlertMessage, agentAlertMessageBody(sim.agent, modal = true, message = "Region restarts in 5 minutes."), true))
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(objId, dialog = ImDialog.MESSAGE_BOX, fromName = "Estate Manager", message = "Estate notice"),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(objId, dialog = ImDialog.FROM_TASK_AS_ALERT, fromName = "Tip Jar", message = "Thank you for your tip!"),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.LoadURL,
                    loadUrlBody(
                        objectName = "Info Kiosk Sign",
                        objectId = objId,
                        ownerId = UUID.randomUUID(),
                        ownerIsGroup = false,
                        message = "Visit orientation guide",
                        url = "https://wiki.secondlife.com/wiki/Getting_started",
                    ),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        fromAgentId = objId,
                        dialog = ImDialog.GOTO_URL,
                        fromName = "Store Board",
                        message = "View catalog",
                        binaryBucket = "https://example.org/catalog\u0000".toByteArray(Charsets.UTF_8),
                    ),
                    true,
                ),
            )

            val snapshot = liveEvents.awaitState(what = "6 live notification events") { it.size == 6 }
            assertEquals(6, snapshot.size)
            assertTrue(snapshot.none { it.id.startsWith("hist_") })

            val byBody = snapshot.associateBy { it.body }
            assertEquals(NotificationKind.SIMULATOR_ALERT, byBody["Parcel entry: Welcome!"]?.kind)
            assertFalse(byBody["Parcel entry: Welcome!"]!!.modal)

            assertEquals(NotificationKind.SIMULATOR_ALERT, byBody["Region restarts in 5 minutes."]?.kind)
            assertTrue(byBody["Region restarts in 5 minutes."]!!.modal)

            assertEquals(NotificationKind.SIMULATOR_ALERT, byBody["Estate notice"]?.kind)
            assertTrue(byBody["Estate notice"]!!.modal)

            assertEquals(NotificationKind.SIMULATOR_ALERT, byBody["Thank you for your tip!"]?.kind)
            assertFalse(byBody["Thank you for your tip!"]!!.modal)

            val loadUrlEvent = byBody["Visit orientation guide"]
            assertNotNull(loadUrlEvent)
            assertEquals(NotificationKind.WEB_LINK, loadUrlEvent!!.kind)
            assertEquals("wiki.secondlife.com", loadUrlEvent.host)

            val gotoUrlEvent = byBody["View catalog"]
            assertNotNull(gotoUrlEvent)
            assertEquals(NotificationKind.WEB_LINK, gotoUrlEvent!!.kind)
            assertEquals("example.org", gotoUrlEvent.host)

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun notificationCodecRoundTripsGroupNoticeAndDecodesLegacyPayload() {
        val groupId = UUID.randomUUID().toString()
        val noticeId = UUID.randomUUID().toString()
        val record = NotificationRecord(
            id = "group_notice_$noticeId",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.GROUP_NOTICE,
            title = "Weekend Gallery Opening & Free Gift",
            subtitle = "Caledon Arts Collective · From Aria Vance",
            body = "Join us at secondlife://Caledon/128/128/24",
            timestampMs = 1_700_000_000_000L,
            status = NotificationStatus.UNREAD,
            senderName = "Aria Vance",
            referenceId = noticeId,
            groupId = groupId,
            hasAttachment = true,
            attachmentName = "Gallery Welcome Box",
            attachmentTypeLabel = "Object",
        )
        val encoded = NotificationCodec.encode(
            app.linkpoint.core.model.PersistedNotifications(
                items = listOf(record),
                doNotDisturb = false,
            ),
        )
        val decoded = NotificationCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.items.size)
        val restored = decoded.items.first()
        assertEquals(NotificationKind.GROUP_NOTICE, restored.kind)
        assertEquals(NotificationCategory.ACTIONABLE, restored.category)
        assertEquals(groupId, restored.groupId)
        assertTrue(restored.hasAttachment)
        assertEquals("Gallery Welcome Box", restored.attachmentName)
        assertEquals("Object", restored.attachmentTypeLabel)

        // Legacy persisted record without groupId/attachment fields still decodes with safe defaults.
        val legacyJson = """
            {"items":[{"id":"alert:1","category":"ALERTS","kind":"SIMULATOR_ALERT","title":"Alert","body":"Old","timestampMs":1000}],"doNotDisturb":true}
        """.trimIndent()
        val legacyDecoded = NotificationCodec.decode(legacyJson)
        assertNotNull(legacyDecoded)
        assertTrue(legacyDecoded!!.doNotDisturb)
        val legacyItem = legacyDecoded.items.single()
        assertEquals(null, legacyItem.groupId)
        assertFalse(legacyItem.hasAttachment)
        assertEquals(null, legacyItem.attachmentName)
        assertEquals(null, legacyItem.attachmentTypeLabel)
    }

    @Test
    fun liveGroupNoticesRouteToNotificationCenterAndResolveOnAttachmentAction() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val liveEvents = session.liveNotifications.recordIn(sc)
            session.connect(login(sim))

            val groupId = UUID.randomUUID()
            val attachedNoticeId = UUID.randomUUID()
            val textOnlyNoticeId = UUID.randomUUID()

            // Live group notice WITH attachment -> ACTIONABLE
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        fromAgentId = groupId,
                        fromGroup = true,
                        toAgentId = sim.agent,
                        dialog = ImDialog.GROUP_NOTICE,
                        sessionId = attachedNoticeId,
                        fromName = "Aria Vance",
                        message = "Weekend Gallery|Join us at secondlife://Caledon/128/128/24",
                        binaryBucket = Messages.encodeGroupNoticeBucket(
                            groupId = groupId,
                            hasAttachment = true,
                            assetType = 6,
                            itemName = "Gallery Welcome Box",
                        ),
                    ),
                    true,
                ),
            )

            // Live text-only group notice -> ALERTS
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        fromAgentId = groupId,
                        fromGroup = true,
                        toAgentId = sim.agent,
                        dialog = ImDialog.GROUP_NOTICE,
                        sessionId = textOnlyNoticeId,
                        fromName = "Aria Vance",
                        message = "Reminder|Doors open at 6 PM SLT",
                        binaryBucket = Messages.encodeGroupNoticeBucket(
                            groupId = groupId,
                            hasAttachment = false,
                        ),
                    ),
                    true,
                ),
            )

            val _ = liveEvents.awaitState(what = "2 live group notice events") { it.size == 2 }
            val byRef = session.notifications.value.associateBy { it.referenceId }

            val attachedRecord = byRef[attachedNoticeId.toString()]
            assertNotNull(attachedRecord)
            assertEquals(NotificationKind.GROUP_NOTICE, attachedRecord!!.kind)
            assertEquals(NotificationCategory.ACTIONABLE, attachedRecord.category)
            assertEquals(NotificationStatus.UNREAD, attachedRecord.status)
            assertEquals(groupId.toString(), attachedRecord.groupId)
            assertTrue(attachedRecord.hasAttachment)
            assertEquals("Gallery Welcome Box", attachedRecord.attachmentName)
            assertEquals("Object", attachedRecord.attachmentTypeLabel)

            val textOnlyRecord = byRef[textOnlyNoticeId.toString()]
            assertNotNull(textOnlyRecord)
            assertEquals(NotificationKind.GROUP_NOTICE, textOnlyRecord!!.kind)
            assertEquals(NotificationCategory.ALERTS, textOnlyRecord.category)
            assertFalse(textOnlyRecord.hasAttachment)
            assertEquals(2, session.unreadNoticeCount.value)
            assertEquals(2, session.unreadNotificationCount.value)

            // Accepting attachment marks linked NotificationRecord as RESOLVED
            val noticeWithAttachment = session.groupNotices.value.first { it.id == attachedNoticeId }
            session.acceptGroupNoticeAttachment(noticeWithAttachment)
            val resolvedRecord = session.notifications.value.first { it.referenceId == attachedNoticeId.toString() }
            assertEquals(NotificationStatus.RESOLVED, resolvedRecord.status)
            assertEquals("Saved to Inventory", resolvedRecord.resolutionSummary)
            assertEquals(1, session.unreadNotificationCount.value)

            // Declining attachment on another live notice marks it RESOLVED as Declined
            val declineNoticeId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        fromAgentId = groupId,
                        fromGroup = true,
                        toAgentId = sim.agent,
                        dialog = ImDialog.GROUP_NOTICE,
                        sessionId = declineNoticeId,
                        fromName = "Aria Vance",
                        message = "Promo Pack|Optional gift",
                        binaryBucket = Messages.encodeGroupNoticeBucket(
                            groupId = groupId,
                            hasAttachment = true,
                            assetType = 3,
                            itemName = "Promo LM",
                        ),
                    ),
                    true,
                ),
            )
            val declineNotice = session.groupNotices.awaitStateValue(what = "decline group notice") { notices ->
                notices.firstOrNull { it.id == declineNoticeId }
            }
            val _ = session.notifications.awaitState(what = "decline notification record") { records ->
                records.any { it.referenceId == declineNoticeId.toString() }
            }
            session.declineGroupNoticeAttachment(declineNotice)
            val declinedRecord = session.notifications.value.first { it.referenceId == declineNoticeId.toString() }
            assertEquals(NotificationStatus.RESOLVED, declinedRecord.status)
            assertEquals("Declined", declinedRecord.resolutionSummary)

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun requestedArchivedGroupNoticePopulatesSingleListWithoutUnreadOrLiveNotification() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            val liveEvents = session.liveNotifications.recordIn(sc)
            session.connect(login(sim))

            val groupId = UUID.randomUUID()
            val archivedNoticeId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ImprovedInstantMessage,
                    imBody(
                        fromAgentId = groupId,
                        fromGroup = true,
                        toAgentId = sim.agent,
                        dialog = ImDialog.GROUP_NOTICE_REQUESTED,
                        sessionId = archivedNoticeId,
                        fromName = "Archivist",
                        message = "Old Event|See secondlife://Caledon/10/20/30",
                        binaryBucket = Messages.encodeGroupNoticeBucket(
                            groupId = groupId,
                            hasAttachment = true,
                            assetType = 3,
                            itemName = "Old LM",
                        ),
                    ),
                    true,
                ),
            )

            val notice = session.groupNotices.awaitStateValue(what = "archived group notice") { notices ->
                notices.firstOrNull { it.id == archivedNoticeId }
            }
            assertEquals("Old Event", notice.subject)
            assertTrue(notice.hasAttachment)
            assertTrue("Archived notice must not write to legacy receivedGroupNotices", session.receivedGroupNotices.value.isEmpty())
            assertEquals(0, session.unreadNoticeCount.value)
            assertEquals(0, session.unreadNotificationCount.value)
            assertTrue("Archived notice must not create Notification Center card", session.notifications.value.isEmpty())
            assertTrue("Archived notice must not emit live notification toast", liveEvents.value.isEmpty())

            session.logout()
            sc.cancel()
        }
    }

    private fun decodeChatFromViewerPackets(sim: FakeSim): List<Triple<String, Int, Int>> = sim.packets
        .filter { it.first == Msg.ChatFromViewer }
        .map { (_, body) ->
            val r = WireReader(body)
            r.uuid() // AgentID
            r.uuid() // SessionID
            val text = r.str2()
            val chatType = r.u8()
            val channel = r.s32()
            Triple(text, chatType, channel)
        }

    @Test
    fun outgoingLocalChatTypingSendsDeduplicatedPacketsRespectsRlvaAndResetsOnDisconnect() = runBlocking {
        assertEquals(0, ChatType.WHISPER)
        assertEquals(1, ChatType.NORMAL)
        assertEquals(2, ChatType.SHOUT)
        assertEquals(4, ChatType.START_TYPING)
        assertEquals(5, ChatType.STOP_TYPING)

        val sc = scope()
        val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        // Disconnected calls must safely no-op without throwing.
        s.setLocalChatTyping(true)
        s.setLocalChatTyping(false)

        FakeSim().use { sim ->
            s.connect(login(sim))

            // Start typing -> one START_TYPING packet; repeated true is deduplicated.
            s.setLocalChatTyping(true)
            s.setLocalChatTyping(true)
            val _ = sim.awaitState(what = "1 ChatFromViewer packet") { decodeChatFromViewerPackets(sim).takeIf { it.size == 1 } }
            delay(100)
            assertEquals(listOf(Triple("", ChatType.START_TYPING, 0)), decodeChatFromViewerPackets(sim))

            // Stop typing -> one STOP_TYPING packet; repeated false is deduplicated.
            s.setLocalChatTyping(false)
            s.setLocalChatTyping(false)
            val _ = sim.awaitState(what = "2 ChatFromViewer packets") { decodeChatFromViewerPackets(sim).takeIf { it.size == 2 } }
            delay(100)
            assertEquals(
                listOf(
                    Triple("", ChatType.START_TYPING, 0),
                    Triple("", ChatType.STOP_TYPING, 0),
                ),
                decodeChatFromViewerPackets(sim),
            )

            // Sending local chat clears active local typing state with STOP_TYPING before chat.
            s.setLocalChatTyping(true)
            val _ = sim.awaitState(what = "3 ChatFromViewer packets") { decodeChatFromViewerPackets(sim).takeIf { it.size == 3 } }
            s.sendChat("hello world", chatType = ChatType.WHISPER, channel = 0)
            val _ = sim.awaitState(what = "5 ChatFromViewer packets") { decodeChatFromViewerPackets(sim).takeIf { it.size == 5 } }
            assertEquals(Triple("", ChatType.STOP_TYPING, 0), decodeChatFromViewerPackets(sim)[3])
            assertEquals(Triple("hello world", ChatType.WHISPER, 0), decodeChatFromViewerPackets(sim)[4])

            // RLVa @sendchat=n blocks outgoing local typing packets without throwing.
            s.setRlvaEnabled(true)
            val rlvaObj = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ChatFromSimulator,
                    WireWriter()
                        .str1("RLV Relay")
                        .uuid(rlvaObj)
                        .uuid(sim.agent)
                        .u8(2) // object
                        .u8(8) // owner say
                        .u8(1)
                        .vec3(0f, 0f, 0f)
                        .str2("@sendchat=n")
                        .toByteArray(),
                    reliable = true,
                ),
            )
            val _ = s.rlvaRestrictions.awaitState(what = "RLVa @sendchat=n") { !s.rlva.canSendChat(0) }
            val countBeforeRlva = decodeChatFromViewerPackets(sim).size
            s.setLocalChatTyping(true)
            s.setLocalChatTyping(false)
            delay(120)
            assertEquals(countBeforeRlva, decodeChatFromViewerPackets(sim).size)

            // Disable RLVa, start typing, then disconnect and reconnect to verify state resets.
            s.setRlvaEnabled(false)
            s.setLocalChatTyping(true)
            val _ = sim.awaitState(what = "ChatFromViewer after disabling RLVa") { decodeChatFromViewerPackets(sim).takeIf { it.size == countBeforeRlva + 1 } }
            s.logout()
        }

        FakeSim().use { sim2 ->
            s.connect(login(sim2))
            s.setLocalChatTyping(true)
            val _ = sim2.awaitState(what = "START_TYPING on reconnect") { decodeChatFromViewerPackets(sim2).takeIf { it.size == 1 } }
            assertEquals(Triple("", ChatType.START_TYPING, 0), decodeChatFromViewerPackets(sim2).single())
            s.logout()
        }
        sc.cancel()
    }

    @Test
    fun outgoingImTypingSendsDeduplicatedPacketsClearsOnSendAndResetsOnDisconnect() = runBlocking {
        val sc = scope()
        val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val pal = UUID.randomUUID()
        // Disconnected calls must safely no-op without throwing.
        s.setImTyping(pal, true)
        s.setImTyping(pal, false)

        FakeSim().use { sim ->
            s.connect(login(sim))

            // Self / null target must be ignored.
            s.setImTyping(Messages.NULL_UUID, true)
            s.setImTyping(sim.agent, true)

            // Start typing -> one TYPING_START; repeated true is deduplicated.
            s.setImTyping(pal, true)
            s.setImTyping(pal, true)
            val _ = sim.awaitState(what = "1 IM sent") { sim.imsSent.takeIf { it.size == 1 } }
            delay(100)
            assertEquals(listOf(Triple(ImDialog.TYPING_START, pal, "")), sim.imsSent.toList())

            // Stop typing -> one TYPING_STOP; repeated false is deduplicated.
            s.setImTyping(pal, false)
            s.setImTyping(pal, false)
            val _ = sim.awaitState(what = "2 IMs sent") { sim.imsSent.takeIf { it.size == 2 } }
            delay(100)
            assertEquals(
                listOf(
                    Triple(ImDialog.TYPING_START, pal, ""),
                    Triple(ImDialog.TYPING_STOP, pal, ""),
                ),
                sim.imsSent.toList(),
            )

            // Sending an IM clears typing state with TYPING_STOP before the message.
            s.setImTyping(pal, true)
            val _ = sim.awaitState(what = "3 IMs sent") { sim.imsSent.takeIf { it.size == 3 } }
            s.sendInstantMessage(pal, "hi there")
            val _ = sim.awaitState(what = "5 IMs sent") { sim.imsSent.takeIf { it.size == 5 } }
            assertEquals(Triple(ImDialog.TYPING_STOP, pal, ""), sim.imsSent[3])
            assertEquals(Triple(0, pal, "hi there"), sim.imsSent[4])

            // Start typing again and disconnect to verify reset on reconnect.
            s.setImTyping(pal, true)
            val _ = sim.awaitState(what = "6 IMs sent") { sim.imsSent.takeIf { it.size == 6 } }
            s.logout()
        }

        FakeSim().use { sim2 ->
            s.connect(login(sim2))
            s.setImTyping(pal, true)
            val _ = sim2.awaitState(what = "TYPING_START on reconnect") { sim2.imsSent.takeIf { it.size == 1 } }
            assertEquals(Triple(ImDialog.TYPING_START, pal, ""), sim2.imsSent.single())
            s.logout()
        }
        sc.cancel()
    }

    private fun decodeAgentAnimationPackets(sim: FakeSim): List<List<Pair<UUID, Boolean>>> = sim.packets
        .filter { it.first == Msg.AgentAnimation }
        .map { (_, body) ->
            val r = WireReader(body)
            val _ = r.uuid() // AgentID
            val _ = r.uuid() // SessionID
            val count = r.u8()
            List(count) {
                val animId = r.uuid()
                val start = r.u8() != 0
                animId to start
            }
        }

    @Test
    fun outgoingLocalChatTypingEmitsMatchingAgentAnimationStartAndStopPackets() = runBlocking {
        val sc = scope()
        val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val customTypingAnim = UUID.randomUUID()
        FakeSim().use { sim ->
            s.connect(login(sim))

            // 1. Default behavior (no AO override): emits ANIM_AGENT_TYPE start & stop alongside START_TYPING / STOP_TYPING.
            s.setLocalChatTyping(true)
            val _ = sim.awaitState(what = "default typing start packets") {
                decodeAgentAnimationPackets(sim).takeIf { it.size == 1 }
            }
            assertEquals(
                listOf(listOf(app.linkpoint.core.scene.AvatarAnimations.TYPE_ANIM_ID to true)),
                decodeAgentAnimationPackets(sim),
            )
            assertEquals(listOf(Triple("", ChatType.START_TYPING, 0)), decodeChatFromViewerPackets(sim))

            s.setLocalChatTyping(false)
            val _ = sim.awaitState(what = "default typing stop packets") {
                decodeAgentAnimationPackets(sim).takeIf { it.size == 2 }
            }
            assertEquals(
                listOf(
                    listOf(app.linkpoint.core.scene.AvatarAnimations.TYPE_ANIM_ID to true),
                    listOf(app.linkpoint.core.scene.AvatarAnimations.TYPE_ANIM_ID to false),
                ),
                decodeAgentAnimationPackets(sim),
            )
            assertEquals(
                listOf(
                    Triple("", ChatType.START_TYPING, 0),
                    Triple("", ChatType.STOP_TYPING, 0),
                ),
                decodeChatFromViewerPackets(sim),
            )

            // 2. Client AO TYPING override: emits custom typing UUID start & stop even if override changes mid-typing.
            s.typingAnimationOverrideProvider = { customTypingAnim }
            s.setLocalChatTyping(true)
            val _ = sim.awaitState(what = "AO typing start packet") {
                decodeAgentAnimationPackets(sim).takeIf { it.size == 3 }
            }
            assertEquals(listOf(customTypingAnim to true), decodeAgentAnimationPackets(sim)[2])

            // Clearing provider mid-typing must still stop the exact custom UUID that was started.
            s.typingAnimationOverrideProvider = null
            s.setLocalChatTyping(false)
            val _ = sim.awaitState(what = "AO typing stop packet") {
                decodeAgentAnimationPackets(sim).takeIf { it.size == 4 }
            }
            assertEquals(listOf(customTypingAnim to false), decodeAgentAnimationPackets(sim)[3])

            s.logout()
        }
        sc.cancel()
    }

    @Test
    fun busyPresenceActivatesDoNotDisturbAndRestoresManualStateOnExit() = runBlocking {
        val store = InMemoryNotificationStore()
        val sc = scope()
        val session = ViewerSession(noHttp, sc, notificationStore = store, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)

        // Default: Online + DND off.
        assertEquals(app.linkpoint.core.tools.PresenceStatus.ONLINE, session.presenceConfig.value.status)
        assertFalse(session.doNotDisturb.value)

        // Entering BUSY activates effective DND automatically.
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)

        // Leaving BUSY to AWAY or ONLINE restores prior manual DND state (false).
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.AWAY)
        assertFalse(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.ONLINE)
        assertFalse(session.doNotDisturb.value)

        // Manual DND=true is preserved across entering and leaving BUSY.
        session.setDoNotDisturb(true)
        assertTrue(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.ONLINE)
        assertTrue("Manual DND must remain enabled after leaving BUSY", session.doNotDisturb.value)

        // Turning off DND while BUSY resets presence to ONLINE and clears effective DND.
        session.setPresence(app.linkpoint.core.tools.PresenceStatus.BUSY)
        assertTrue(session.doNotDisturb.value)
        session.setDoNotDisturb(false)
        assertEquals(app.linkpoint.core.tools.PresenceStatus.ONLINE, session.presenceConfig.value.status)
        assertFalse(session.doNotDisturb.value)

        sc.cancel()
    }

    @Test
    fun teleportPrunesWorldScriptPermissionAndExpiresNotificationWhilePreservingUnrelatedNotifications() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { dest ->
                val sc = scope()
                val s = createTestViewerSession(http = noHttp, scope = sc)
                try {
                    s.connect(login(origin))
                    val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }

                    val worldDebitTaskId = UUID.fromString("20000000-0000-4000-8000-000000000001")
                    val wornHudTaskId = UUID.fromString("20000000-0000-4000-8000-000000000002")
                    val urlObjId = UUID.fromString("20000000-0000-4000-8000-000000000003")
                    val itemId = UUID.fromString("20000000-0000-4000-8000-000000000004")

                    s.scene.putForTest(
                        SimObject(
                            localId = 1L,
                            fullId = origin.agent,
                            parentId = 0L,
                            pcode = PCode.AVATAR,
                            attachmentPoint = 0,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 600L,
                            fullId = wornHudTaskId,
                            parentId = 1L,
                            pcode = PCode.PRIM,
                            attachmentPoint = AttachmentPoint.HUD_CENTER,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 601L,
                            fullId = worldDebitTaskId,
                            parentId = 0L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )

                    origin.inject(
                        Outgoing(
                            Msg.ScriptQuestion,
                            scriptQuestionBody(
                                taskId = worldDebitTaskId,
                                itemId = itemId,
                                objectName = "World Vendor",
                                objectOwner = "Merchant Resident",
                                questions = ScriptPermissionPrompt.PERM_DEBIT,
                            ),
                            true,
                        ),
                    )
                    origin.inject(
                        Outgoing(
                            Msg.ScriptQuestion,
                            scriptQuestionBody(
                                taskId = wornHudTaskId,
                                itemId = itemId,
                                objectName = "AO HUD",
                                objectOwner = "Test Resident",
                                questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
                            ),
                            true,
                        ),
                    )
                    origin.inject(
                        Outgoing(
                            Msg.LoadURL,
                            loadUrlBody(
                                objectName = "Info Kiosk",
                                objectId = urlObjId,
                                ownerId = UUID.randomUUID(),
                                ownerIsGroup = false,
                                message = "Visit our docs",
                                url = "https://example.org/docs",
                            ),
                            true,
                        ),
                    )

                    val queuedPerms = s.scriptPermissions.awaitState(what = "2 script permissions queued") { it.size == 2 }
                    val _ = s.notifications.awaitState(what = "3 notifications recorded") { it.size == 3 }
                    val _ = s.unreadNotificationCount.awaitState(what = "3 unread notifications recorded") { it == 3 }

                    val worldPerm = queuedPerms.first { it.taskId == worldDebitTaskId }
                    val wornPerm = queuedPerms.first { it.taskId == wornHudTaskId }
                    val worldPermRef = s.scriptPermissionRefId(worldPerm)
                    val wornPermRef = s.scriptPermissionRefId(wornPerm)

                    origin.packets.clear()
                    s.enterSimulator(
                        ip = "127.0.0.1",
                        port = dest.socket.localPort,
                        seedCapability = "",
                        isRegionCrossing = false,
                        startCapabilities = false,
                    )

                    assertEquals(listOf(wornHudTaskId), s.scriptPermissions.value.map { it.taskId })
                    assertEquals(2, s.unreadNotificationCount.value)

                    val worldNotif = s.notifications.value.first { it.referenceId == worldPermRef }
                    assertEquals(NotificationStatus.EXPIRED, worldNotif.status)
                    assertEquals("Expired (left region)", worldNotif.resolutionSummary)

                    val wornNotif = s.notifications.value.first { it.referenceId == wornPermRef }
                    assertEquals(NotificationStatus.UNREAD, wornNotif.status)

                    val webLinkNotif = s.notifications.value.first { it.kind == NotificationKind.WEB_LINK }
                    assertEquals(NotificationStatus.UNREAD, webLinkNotif.status)

                    assertTrue(
                        "Pruning must not transmit ScriptAnswerYes to origin",
                        origin.packets.none { it.first == Msg.ScriptAnswerYes },
                    )
                    assertTrue(
                        "Pruning must not transmit ScriptAnswerYes to destination",
                        dest.packets.none { it.first == Msg.ScriptAnswerYes },
                    )
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test
    fun clearReadNotificationsWithSnapshotAndRestoreRoundTripMergesDeduplicatesAndPersists() = runBlocking {
        FakeSim("UndoSim", 1000, 1000).use { sim ->
            val store = InMemoryNotificationStore()
            var now = 10_000L
            val sc = scope()
            val s = ViewerSession(
                http = noHttp,
                scope = sc,
                notificationStore = store,
                clock = { now },
                endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL,
            )
            try {
                s.connect(login(sim))
                val _ = s.region.awaitStateValue(what = "UndoSim region") { it?.takeIf { r -> r.name == "UndoSim" } }

                now = 10_100L
                s.onAlertMessage("First alert", modal = false)
                now = 10_200L
                s.onAlertMessage("Second alert", modal = false)
                now = 10_300L
                s.onAlertMessage("Third alert", modal = false)

                val initial = s.notifications.value
                assertEquals(3, initial.size)
                val firstId = initial.first { it.body == "First alert" }.id
                val secondId = initial.first { it.body == "Second alert" }.id
                val thirdId = initial.first { it.body == "Third alert" }.id

                s.markNotificationRead(firstId)
                s.dismissNotification(secondId)

                val removed = s.clearReadNotificationsWithSnapshot()
                assertEquals(2, removed.size)
                assertEquals(setOf(firstId, secondId), removed.map { it.id }.toSet())
                assertEquals(listOf(thirdId), s.notifications.value.map { it.id })
                assertEquals(listOf(thirdId), store.load(sim.agent)?.items?.map { it.id })

                // Clearing again with only UNREAD remaining returns empty snapshot.
                assertTrue(s.clearReadNotificationsWithSnapshot().isEmpty())

                // A new notification arrives during the 5-second Undo window.
                now = 10_400L
                s.onAlertMessage("Fourth alert", modal = false)
                val fourthId = s.notifications.value.first { it.body == "Fourth alert" }.id

                // Restoring merges with newer items, deduplicates by ID, sorts newest-first, and persists.
                val duplicateAndExtra = removed + listOf(
                    s.notifications.value.first { it.id == fourthId }.copy(body = "Stale duplicate"),
                    removed.first(),
                )
                s.restoreClearedNotifications(duplicateAndExtra)

                val restored = s.notifications.value
                assertEquals(listOf(fourthId, thirdId, secondId, firstId), restored.map { it.id })
                assertEquals("Fourth alert", restored.first().body)
                assertEquals(listOf(fourthId, thirdId, secondId, firstId), store.load(sim.agent)?.items?.map { it.id })

                // Restoring beyond MAX_HISTORY caps the persisted list at NotificationCodec.MAX_HISTORY.
                val overflow = (1..NotificationCodec.MAX_HISTORY + 15).map { idx ->
                    NotificationRecord(
                        id = "overflow_$idx",
                        category = NotificationCategory.ALERTS,
                        kind = NotificationKind.SIMULATOR_ALERT,
                        title = "Overflow $idx",
                        body = "Body $idx",
                        timestampMs = idx.toLong(),
                        status = NotificationStatus.READ,
                    )
                }
                s.restoreClearedNotifications(overflow)
                assertEquals(NotificationCodec.MAX_HISTORY, s.notifications.value.size)
                assertEquals(NotificationCodec.MAX_HISTORY, store.load(sim.agent)?.items?.size)
                assertEquals(fourthId, s.notifications.value.first().id)
            } finally {
                s.logout()
                sc.cancel()
            }
        }
    }
}
