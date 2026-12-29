package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.model.ScriptTeleportRequestEvent
import app.linkpoint.core.net.*
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Script dialogs (llDialog / llTextBox): the ScriptDialog wire layout and reply
 * construction (official message template), the text-box marker semantics from
 * React-Linkpoint's interactions layer, and what the session does with them.
 */
class ScriptDialogTest {
    private val obj = UUID.fromString("0b0b0b0b-0000-4000-8000-000000000002")
    private val image = UUID.fromString("11111111-2222-4333-8444-555555555555")
    private val owner = UUID.fromString("0c0c0c0c-0000-4000-8000-000000000003")

    /** A ScriptDialog body in template order: Data block, Buttons block, optional OwnerData block. */
    private fun dialogBody(
        buttons: List<String>,
        channel: Int = -1234,
        withOwner: Boolean = false,
        objectName: String = "Vendor Door",
        message: String = "Pick one",
        objectId: UUID = obj,
    ): ByteArray {
        val w = WireWriter().uuid(objectId).str1("Object").str1("Owner").str1(objectName).str2(message).s32(channel).uuid(image).u8(buttons.size)
        buttons.forEach { w.str1(it) }
        if (withOwner) w.u8(1).uuid(owner)
        return w.toByteArray()
    }

    // ---- wire numbers ---------------------------------------------------------------------------

    @Test fun scriptDialogWireNumbersMatchTheTemplate() {
        // message_template.msg: ScriptDialog Low 190 Trusted Zerocoded, ScriptDialogReply
        // Low 191 NotTrusted Zerocoded. Low 430 is LargeGenericMessage and Low 431 is
        // ObjectBypassModUpdate — the trunk shipped 430/431 (da6e1b062, F393.1) and script
        // dialogs were silently broken on the real grid, because FakeSim speaks the same
        // constants both ends and every other test compares constant-to-constant. Pin the
        // literal numbers, and the parse/reply paths against them.
        val low190 = (0xFFFF0000L or 190L).toInt()
        val low191 = (0xFFFF0000L or 191L).toInt()
        assertEquals(low190, Msg.ScriptDialog)
        assertEquals(low191, Msg.ScriptDialogReply)
        // 430/431 belong to LargeGenericMessage / ObjectBypassModUpdate — pin them to
        // their real owners so they can never be re-assigned to dialogs.
        assertEquals((0xFFFF0000L or 430L).toInt(), Msg.LargeGenericMessage)
        assertEquals((0xFFFF0000L or 431L).toInt(), Msg.ObjectBypassModUpdate)
        assertTrue(Messages.parse(low190, dialogBody(listOf("Open"))) is Incoming.ScriptDialog)
        assertTrue(Messages.parse((0xFFFF0000L or 430L).toInt(), dialogBody(listOf("Open"))) is Incoming.Unhandled)
        val agent = UUID.randomUUID()
        val session = UUID.randomUUID()
        assertEquals(low191, Messages.scriptDialogReply(agent, session, obj, -1234, 0, "Open").id)
    }

    @Test fun scriptDialogRoundTripsOnTheLiteralWireIds() {
        // F393.1 regression test: the wire ids here are hand-written literals
        // (0xFFFF00BE / 0xFFFF00BF), never Msg.ScriptDialog / Msg.ScriptDialogReply —
        // FakeSim speaks the same constants both ends, so only a literal test can
        // catch a wrong number. Fails on the 430/431 trunk, passes after the fix.
        val wire190 = 0xFFFF00BEL.toInt()
        val wire191 = 0xFFFF00BFL.toInt()
        val packet = PacketCodec.encode(1, 0, wire190, dialogBody(listOf("Open", "Close")))
        // The message number sits at offset 6 (flags + sequence + extra): ff ff 00 be.
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0xBE.toByte()),
            packet.copyOfRange(6, 10),
        )
        val decoded = PacketCodec.decode(packet)
        assertEquals(wire190, decoded.messageId)
        val m = Messages.parse(decoded.messageId, decoded.body) as Incoming.ScriptDialog
        assertEquals(obj, m.objectId)
        assertEquals("Object", m.ownerFirstName)
        assertEquals("Owner", m.ownerLastName)
        assertEquals("Vendor Door", m.objectName)
        assertEquals("Pick one", m.message)
        assertEquals(-1234, m.channel)
        assertEquals(image, m.imageId)
        assertEquals(listOf("Open", "Close"), m.buttons)
        assertNull(m.ownerId)
        val agent = UUID.randomUUID()
        val session = UUID.randomUUID()
        val reply = Messages.scriptDialogReply(agent, session, obj, -1234, 1, "Close")
        val replyPacket = PacketCodec.encode(2, 0, reply.id, reply.body)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0xBF.toByte()),
            replyPacket.copyOfRange(6, 10),
        )
    }

    // ---- message parsing ------------------------------------------------------------------------

    @Test fun scriptDialogParses() {
        val m = Messages.parse(Msg.ScriptDialog, dialogBody(listOf("Open", "Close"))) as Incoming.ScriptDialog
        assertEquals(obj, m.objectId)
        assertEquals("Object", m.ownerFirstName)
        assertEquals("Owner", m.ownerLastName)
        assertEquals("Vendor Door", m.objectName)
        assertEquals("Pick one", m.message)
        assertEquals(-1234, m.channel)
        assertEquals(image, m.imageId)
        assertEquals(listOf("Open", "Close"), m.buttons)
        assertNull(m.ownerId)
    }

    @Test fun scriptDialogParsesTheOwnerDataBlock() {
        val m = Messages.parse(Msg.ScriptDialog, dialogBody(listOf("OK"), withOwner = true)) as Incoming.ScriptDialog
        assertEquals(owner, m.ownerId)
        assertEquals(listOf("OK"), m.buttons)
    }

    @Test fun truncatedScriptDialogIsUnhandledNotACrash() {
        assertTrue(Messages.parse(Msg.ScriptDialog, ByteArray(10)) is Incoming.Unhandled)
        // Everything but the last button label.
        val full = dialogBody(listOf("Open", "Close"))
        assertTrue(Messages.parse(Msg.ScriptDialog, full.copyOf(full.size - 2)) is Incoming.Unhandled)
    }

    // ---- reply construction ---------------------------------------------------------------------

    @Test fun replyCarriesObjectChannelIndexAndLabel() {
        val agent = UUID.randomUUID()
        val session = UUID.randomUUID()
        val out = Messages.scriptDialogReply(agent, session, obj, -1234, 1, "Close")
        assertEquals(Msg.ScriptDialogReply, out.id)
        assertTrue(out.reliable)
        val r = WireReader(out.body)
        assertEquals(agent, r.uuid())
        assertEquals(session, r.uuid())
        assertEquals(obj, r.uuid())
        assertEquals(-1234, r.s32())
        assertEquals(1, r.s32())
        assertEquals("Close", r.str1())
        assertEquals(0, r.remaining)
    }

    // ---- text-box semantics ---------------------------------------------------------------------

    @Test fun theMarkerMakesItATextBoxAndIsNotAChoice() {
        val d = ScriptDialog(obj, "Door", "Object Owner", "Say the word", -5, image, listOf(ScriptDialog.TEXT_BOX_MARKER))
        assertTrue(d.isTextBox)
        assertEquals(0, d.textBoxIndex)
        assertEquals(emptyList<String>(), d.visibleButtons)
        val plain = ScriptDialog(obj, "Door", "Object Owner", "Pick", -5, image, listOf("A", "B"))
        assertFalse(plain.isTextBox)
        assertEquals(-1, plain.textBoxIndex)
        assertEquals(listOf("A", "B"), plain.visibleButtons)
    }

    // ---- session ---------------------------------------------------------------------------------

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(), sessionId = UUID.randomUUID().toString(), secureSessionId = "", circuitCode = 99,
        simIp = "127.0.0.1", simPort = sim.socket.localPort, seedCapability = "", firstName = "Test", lastName = "Resident",
        regionX = 256000, regionY = 256256, message = "", buddies = emptyList(), inventoryRootId = null, mfaHash = null, raw = emptyMap(),
    )

    @Test fun dialogsQueueInArrivalOrderAndAButtonAnswerRepliesAndDequeues() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            val paintObj = UUID.fromString("0b0b0b0b-0000-4000-8000-000000000099")
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf("Open", "Close")), true))
            sim.inject(
                Outgoing(
                    Msg.ScriptDialog,
                    dialogBody(listOf("Red"), channel = -77, objectName = "Paint", message = "Colour?", objectId = paintObj),
                    true,
                ),
            )
            val queue = s.dialogs.awaitState(what = "2 queued dialogs") { it.size == 2 }
            assertEquals("Vendor Door", queue[0].objectName)
            assertEquals("Paint", queue[1].objectName)
            assertEquals("Object Owner", queue[0].ownerName)
            assertEquals(-1234, queue[0].channel)
            assertFalse(queue[0].isTextBox)

            assertTrue(s.answerDialog(queue[0], 1))
            val reply = sim.awaitState(what = "dialog reply") { it.dialogReplies.firstOrNull() }
            assertEquals(DialogReplySeen(obj, -1234, 1, "Close"), reply)
            assertEquals(listOf("Paint"), s.dialogs.value.map { it.objectName })

            // A bad index answers nothing and keeps the dialog queued.
            assertFalse(s.answerDialog(queue[1], 5))
            assertEquals(1, s.dialogs.value.size)
            assertEquals(1, sim.dialogReplies.size)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun aTextBoxAnswersWithTheTypedTextAtTheMarkerIndex() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf(ScriptDialog.TEXT_BOX_MARKER), channel = -9, objectName = "Guestbook", message = "Sign it"), true))
            val dialog = s.dialogs.awaitStateValue(what = "textbox dialog") { it.firstOrNull() }
            assertTrue(dialog.isTextBox)

            // Buttons are not an answer to a text box.
            assertFalse(s.answerDialog(dialog, 0))
            assertTrue(sim.dialogReplies.isEmpty())
            assertEquals(1, s.dialogs.value.size)

            assertTrue(s.answerDialogText(dialog, "Kilroy was here"))
            val reply = sim.awaitState(what = "textbox reply") { it.dialogReplies.firstOrNull() }
            assertEquals(DialogReplySeen(obj, -9, 0, "Kilroy was here"), reply)
            assertTrue(s.dialogs.value.isEmpty())
            s.logout()
            sc.cancel()
        }
    }

    @Test fun aTextBoxAllowsEmptySubmissionAndResolvesNotification() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            sim.inject(
                Outgoing(
                    Msg.ScriptDialog,
                    dialogBody(listOf(ScriptDialog.TEXT_BOX_MARKER), channel = -19, objectName = "Hovertext", message = "Leave blank to clear"),
                    true,
                ),
            )
            val dialog = s.dialogs.awaitStateValue(what = "empty textbox dialog") { it.firstOrNull() }
            val _ = s.notifications.awaitState(what = "textbox notification") { it.size == 1 }
            val refId = s.scriptDialogRefId(dialog)

            assertTrue(s.answerDialogText(dialog, ""))
            val reply = sim.awaitState(what = "empty textbox reply") { it.dialogReplies.firstOrNull() }
            assertEquals(DialogReplySeen(obj, -19, dialog.textBoxIndex, ""), reply)
            assertTrue(s.dialogs.value.isEmpty())
            val notif = s.notifications.value.firstOrNull { it.referenceId == refId }
            assertNotNull(notif)
            assertEquals(NotificationStatus.RESOLVED, notif!!.status)
            assertEquals(0, s.unreadNotificationCount.value)
            s.logout()
            sc.cancel()
        }
    }

    @Test fun sameObjectDialogReplacesInPlaceAndExpiresSupersededNotification() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val hudObj = UUID.fromString("0b0b0b0b-0000-4000-8000-000000000101")
            val vendorObj = UUID.fromString("0b0b0b0b-0000-4000-8000-000000000102")

            sim.inject(
                Outgoing(
                    Msg.ScriptDialog,
                    dialogBody(listOf("Page 1A", "Next"), channel = -50, objectName = "Pose HUD", message = "Main menu", objectId = hudObj),
                    true,
                ),
            )
            val firstHud = s.dialogs.awaitStateValue(what = "first HUD dialog") { it.firstOrNull { d -> d.objectId == hudObj } }
            val firstHudRef = s.scriptDialogRefId(firstHud)

            sim.inject(
                Outgoing(
                    Msg.ScriptDialog,
                    dialogBody(listOf("Buy"), channel = -60, objectName = "Vendor", message = "Buy item?", objectId = vendorObj),
                    true,
                ),
            )
            val _ = s.dialogs.awaitState(what = "two distinct dialogs queued") { it.size == 2 }
            val _ = s.unreadNotificationCount.awaitState(what = "2 unread notifications") { it == 2 }

            // Refresh the first object's menu: must replace at index 0, preserve vendor at index 1,
            // expire the first HUD notification, and send no synthetic ScriptDialogReply.
            sim.inject(
                Outgoing(
                    Msg.ScriptDialog,
                    dialogBody(listOf("Back", "Page 2A"), channel = -50, objectName = "Pose HUD", message = "Submenu", objectId = hudObj),
                    true,
                ),
            )
            val updatedQueue = s.dialogs.awaitState(what = "HUD dialog replaced in place") { q ->
                q.size == 2 && q[0].objectId == hudObj && q[0].message == "Submenu"
            }
            assertEquals(listOf(hudObj, vendorObj), updatedQueue.map { it.objectId })
            assertEquals(listOf("Back", "Page 2A"), updatedQueue[0].buttons)
            assertEquals("Buy item?", updatedQueue[1].message)

            val _ = s.notifications.awaitState(what = "3 notification records total") { it.size == 3 }
            val supersededNotif = s.notifications.value.firstOrNull { it.referenceId == firstHudRef }
            assertNotNull("Superseded dialog notification must remain in history", supersededNotif)
            assertEquals(NotificationStatus.EXPIRED, supersededNotif!!.status)
            assertEquals(ViewerSession.SCRIPT_DIALOG_SUPERSEDED_SUMMARY, supersededNotif.resolutionSummary)

            val activeHudNotif = s.notifications.value.firstOrNull { it.referenceId == s.scriptDialogRefId(updatedQueue[0]) }
            assertNotNull("Replacement dialog notification must be recorded", activeHudNotif)
            assertEquals(NotificationStatus.UNREAD, activeHudNotif!!.status)
            assertEquals(2, s.unreadNotificationCount.value)

            delay(150)
            assertTrue("Superseding must not send synthetic ScriptDialogReply", sim.dialogReplies.isEmpty())
            assertFalse(sim.received.contains(Msg.ScriptDialogReply))

            s.logout()
            sc.cancel()
        }
    }

    @Test fun distinctObjectDialogsPreserveFifoOrderAndRespectMaxPendingCap() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val objectIds = (1..27).map { i ->
                UUID.fromString("0b0b0b0b-0000-4000-8000-%012d".format(i))
            }
            objectIds.forEachIndexed { idx, id ->
                sim.inject(
                    Outgoing(
                        Msg.ScriptDialog,
                        dialogBody(listOf("OK"), channel = -100 - idx, objectName = "Obj $idx", message = "Msg $idx", objectId = id),
                        true,
                    ),
                )
            }

            val capped = s.dialogs.awaitState(what = "25 dialogs capped at latest") { q ->
                q.size == 25 && q.last().objectId == objectIds.last()
            }
            assertEquals(objectIds.drop(2), capped.map { it.objectId })
            s.logout()
            sc.cancel()
        }
    }

    @Test fun dismissingSendsNothing() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf("Open")), true))
            val dialog = s.dialogs.awaitStateValue(what = "dialog to dismiss") { it.firstOrNull() }
            s.dismissDialog(dialog)
            assertTrue(s.dialogs.value.isEmpty())
            delay(300) // long enough for a reply to have arrived if one were sent
            assertTrue(sim.dialogReplies.isEmpty())
            assertFalse(sim.received.contains(Msg.ScriptDialogReply))
            s.logout()
            sc.cancel()
        }
    }

    @Test fun overlongTextIsRefusedAndStaysQueued() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf(ScriptDialog.TEXT_BOX_MARKER)), true))
            val dialog = s.dialogs.awaitStateValue(what = "overlong textbox dialog") { it.firstOrNull() }
            assertFalse(s.answerDialogText(dialog, "x".repeat(ScriptDialog.MAX_REPLY_BYTES + 1)))
            assertEquals(1, s.dialogs.value.size)
            assertTrue(sim.dialogReplies.isEmpty())
            s.logout()
            sc.cancel()
        }
    }

    // ---- ScriptTeleportRequest (Low 195) --------------------------------------------------------

    private fun scriptTeleportRequestBody(
        objectName: String = "Venue Kiosk",
        simName: String = "Da Boom",
        simPosition: FloatArray = floatArrayOf(128.4f, 64.6f, 25.2f),
        lookAt: FloatArray = floatArrayOf(1f, 0f, 0f),
    ): ByteArray = WireWriter()
        .str1(objectName)
        .str1(simName)
        .vec3(simPosition[0], simPosition[1], simPosition[2])
        .vec3(lookAt[0], lookAt[1], lookAt[2])
        .toByteArray()

    @Test fun scriptTeleportRequestWireIdAndParsingMatchTemplate() {
        val low195 = (0xFFFF0000L or 195L).toInt()
        assertEquals(low195, Msg.ScriptTeleportRequest)
        val body = scriptTeleportRequestBody(
            objectName = "Shop Map Kiosk",
            simName = "Morris",
            simPosition = floatArrayOf(120.25f, 80.75f, 32.5f),
            lookAt = floatArrayOf(0f, 1f, 0f),
        )
        val parsed = Messages.parse(low195, body) as Incoming.ScriptTeleportRequest
        assertEquals("Shop Map Kiosk", parsed.objectName)
        assertEquals("Morris", parsed.simName)
        assertArrayEquals(floatArrayOf(120.25f, 80.75f, 32.5f), parsed.simPosition, 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), parsed.lookAt, 1e-5f)

        // Truncated body must return Unhandled, never throw.
        assertTrue(Messages.parse(low195, body.copyOf(body.size - 4)) is Incoming.Unhandled)
    }

    @Test fun scriptTeleportRequestEmitsForUnmutedSenderAndIgnoresMutedObject() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            // recordIn subscribes eagerly (UNDISPATCHED) and accumulates into a
            // StateFlow, so the await below wakes on the emitted event instead
            // of polling a collector-fed list. The collector lives in sc, which
            // the test cancels at the end.
            val received = s.scriptTeleportRequests.recordIn(sc)

            // Mute an object by name and inject a request from it: must be ignored.
            s.muteEntity(UUID(0, 0), "Spam Kiosk", isObject = true)
            sim.inject(
                Outgoing(
                    Msg.ScriptTeleportRequest,
                    scriptTeleportRequestBody(objectName = "Spam Kiosk", simName = "BlockedSim"),
                    true,
                ),
            )
            // Inject an unmuted kiosk request: must be emitted with rounded coordinates.
            sim.inject(
                Outgoing(
                    Msg.ScriptTeleportRequest,
                    scriptTeleportRequestBody(
                        objectName = "Venue Kiosk",
                        simName = "Da Boom",
                        simPosition = floatArrayOf(128.4f, 64.6f, 25.2f),
                    ),
                    true,
                ),
            )

            // Same 5_000ms guard the poll had, now labelled. A muted-kiosk event
            // arriving first would be returned here and fail the assertions
            // below rather than being skipped.
            val event = received.awaitStateValue(
                timeoutMs = 5_000L,
                what = "unmuted script teleport request",
            ) { it.firstOrNull() }
            assertEquals(1, received.value.size)
            assertEquals("Venue Kiosk", event.objectName)
            assertEquals("Da Boom", event.simName)
            assertEquals(128, event.x)
            assertEquals(65, event.y)
            assertEquals(25, event.z)
            assertEquals("Da Boom", event.toSlurlDestination().region)

            s.logout()
            sc.cancel()
        }
    }

    // ---- Worn HUD provenance & disconnect/reconnect dialog cleanup ------------------------------

    @Test fun scriptDialogMarksWornHudObjectsAndChildPrimsButNotWorldObjects() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))

            val hudRootId = UUID.fromString("10000000-0000-4000-8000-000000000001")
            val hudChildId = UUID.fromString("10000000-0000-4000-8000-000000000002")
            val worldObjId = UUID.fromString("10000000-0000-4000-8000-000000000003")

            s.scene.putForTest(
                SimObject(
                    localId = 500L,
                    fullId = hudRootId,
                    parentId = 1L,
                    pcode = PCode.PRIM,
                    attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
                ),
            )
            s.scene.putForTest(
                SimObject(
                    localId = 501L,
                    fullId = hudChildId,
                    parentId = 500L,
                    pcode = PCode.PRIM,
                    attachmentPoint = 0,
                ),
            )
            s.scene.putForTest(
                SimObject(
                    localId = 502L,
                    fullId = worldObjId,
                    parentId = 0L,
                    pcode = PCode.PRIM,
                    attachmentPoint = 0,
                ),
            )

            fun bodyFor(id: UUID, name: String): ByteArray = WireWriter()
                .uuid(id).str1("Object").str1("Owner").str1(name).str2("Menu").s32(-10).uuid(image)
                .u8(1).str1("OK")
                .toByteArray()

            sim.inject(Outgoing(Msg.ScriptDialog, bodyFor(hudRootId, "AO HUD"), true))
            sim.inject(Outgoing(Msg.ScriptDialog, bodyFor(hudChildId, "AO HUD Button"), true))
            sim.inject(Outgoing(Msg.ScriptDialog, bodyFor(worldObjId, "World Vendor"), true))

            val queue = s.dialogs.awaitState(what = "3 dialogs queued") { it.size == 3 }
            assertTrue("HUD root dialog must be marked isFromWornHud", queue[0].isFromWornHud)
            assertTrue("HUD child prim dialog must be marked isFromWornHud", queue[1].isFromWornHud)
            assertFalse("World object dialog must not be marked isFromWornHud", queue[2].isFromWornHud)

            s.logout()
            sc.cancel()
        }
    }

    @Test fun disconnectAndReconnectResetClearsQueuedDialogs() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val s = ViewerSession(noHttp, sc, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
            s.connect(login(sim))
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf("Open")), true))
            val _ = s.dialogs.awaitStateValue(what = "dialog queued before disconnect") { it.firstOrNull() }
            assertEquals(1, s.dialogs.value.size)

            // Trigger disconnect/reconnect teardown with preserved reconnect state.
            s.cancelConnection(preserveReconnectState = true)
            assertTrue("Queued dialogs must be cleared on disconnect/reconnect reset", s.dialogs.value.isEmpty())

            sc.cancel()
        }
    }

    // ---- Teleport & region-crossing prompt pruning ----------------------------------------------

    @Test fun teleportPrunesWorldDialogsAndPreservesWornHudAndBodyAttachmentDialogs() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Destination", 2000, 2001).use { dest ->
                val sc = scope()
                val s = createTestViewerSession(http = noHttp, scope = sc)
                try {
                    s.connect(login(origin))
                    val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }

                    val hudRootId = UUID.fromString("10000000-0000-4000-8000-000000000101")
                    val hudChildId = UUID.fromString("10000000-0000-4000-8000-000000000102")
                    val bodyAttachId = UUID.fromString("10000000-0000-4000-8000-000000000103")
                    val worldObjId = UUID.fromString("10000000-0000-4000-8000-000000000104")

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
                            localId = 500L,
                            fullId = hudRootId,
                            parentId = 1L,
                            pcode = PCode.PRIM,
                            attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 501L,
                            fullId = hudChildId,
                            parentId = 500L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 502L,
                            fullId = bodyAttachId,
                            parentId = 1L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 1, // Chest
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 503L,
                            fullId = worldObjId,
                            parentId = 0L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )

                    fun bodyFor(id: UUID, name: String, channel: Int): ByteArray = WireWriter()
                        .uuid(id).str1("Object").str1("Owner").str1(name).str2("Menu").s32(channel).uuid(image)
                        .u8(1).str1("OK")
                        .toByteArray()

                    origin.inject(Outgoing(Msg.ScriptDialog, bodyFor(hudRootId, "AO HUD", -10), true))
                    origin.inject(Outgoing(Msg.ScriptDialog, bodyFor(hudChildId, "AO HUD Button", -11), true))
                    origin.inject(Outgoing(Msg.ScriptDialog, bodyFor(bodyAttachId, "Collar", -12), true))
                    origin.inject(Outgoing(Msg.ScriptDialog, bodyFor(worldObjId, "World Vendor", -13), true))

                    val queued = s.dialogs.awaitState(what = "4 dialogs queued before teleport") { it.size == 4 }
                    val _ = s.notifications.awaitState(what = "4 notifications recorded before teleport") { it.size == 4 }
                    val _ = s.unreadNotificationCount.awaitState(what = "4 unread notifications before teleport") { it == 4 }
                    val worldDialog = queued.first { it.objectId == worldObjId }
                    val worldRefId = s.scriptDialogRefId(worldDialog)

                    origin.packets.clear()
                    s.enterSimulator(
                        ip = "127.0.0.1",
                        port = dest.socket.localPort,
                        seedCapability = "",
                        isRegionCrossing = false,
                        startCapabilities = false,
                    )

                    val remainingIds = s.dialogs.value.map { it.objectId }.toSet()
                    assertEquals(setOf(hudRootId, hudChildId, bodyAttachId), remainingIds)

                    val worldNotification = s.notifications.value.firstOrNull { it.referenceId == worldRefId }
                    assertNotNull("World dialog notification must still exist in history", worldNotification)
                    assertEquals(NotificationStatus.EXPIRED, worldNotification!!.status)
                    assertEquals("Expired (left region)", worldNotification.resolutionSummary)
                    assertEquals(3, s.unreadNotificationCount.value)

                    assertTrue(
                        "Pruning must not transmit synthetic ScriptDialogReply on origin",
                        origin.packets.none { it.first == Msg.ScriptDialogReply },
                    )
                    assertTrue(
                        "Pruning must not transmit synthetic ScriptDialogReply on destination",
                        dest.packets.none { it.first == Msg.ScriptDialogReply },
                    )
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test fun timedOutTeleportRollbackPreservesQueuedPromptsAndUnreadNotifications() = runBlocking {
        FakeSim("Origin", 1000, 1001).use { origin ->
            FakeSim("Unresponsive", 2000, 2001).use { unresponsive ->
                unresponsive.silent = true
                val sc = scope()
                val s = createTestViewerSession(http = noHttp, scope = sc)
                try {
                    s.connect(login(origin))
                    val _ = s.region.awaitStateValue(what = "Origin region") { it?.takeIf { r -> r.name == "Origin" } }

                    val worldDialogObjId = UUID.fromString("10000000-0000-4000-8000-000000000201")
                    val worldPermTaskId = UUID.fromString("10000000-0000-4000-8000-000000000202")
                    val worldPermItemId = UUID.fromString("10000000-0000-4000-8000-000000000203")

                    val dialogPacketBody = WireWriter()
                        .uuid(worldDialogObjId).str1("Vendor").str1("Owner").str1("World Vendor").str2("Buy?").s32(-20).uuid(image)
                        .u8(1).str1("Yes")
                        .toByteArray()
                    val permPacketBody = WireWriter()
                        .uuid(worldPermTaskId).uuid(worldPermItemId).str1("Tip Jar").str1("Owner").s32(ScriptPermissionPrompt.PERM_DEBIT)
                        .toByteArray()

                    origin.inject(Outgoing(Msg.ScriptDialog, dialogPacketBody, true))
                    origin.inject(Outgoing(Msg.ScriptQuestion, permPacketBody, true))

                    val dialog = s.dialogs.awaitStateValue(what = "world dialog queued") { it.firstOrNull() }
                    val perm = s.scriptPermissions.awaitStateValue(what = "world permission queued") { it.firstOrNull() }
                    val _ = s.notifications.awaitState(what = "2 notifications recorded before rollback") { it.size == 2 }
                    val _ = s.unreadNotificationCount.awaitState(what = "2 unread notifications before rollback") { it == 2 }

                    val failed = runCatching {
                        s.enterSimulator(
                            ip = "127.0.0.1",
                            port = unresponsive.socket.localPort,
                            seedCapability = "",
                            timeoutMs = 150L,
                            isRegionCrossing = false,
                            startCapabilities = false,
                        )
                    }
                    assertTrue("Timed-out enterSimulator must fail with IOException", failed.exceptionOrNull() is java.io.IOException)

                    assertEquals(listOf(dialog), s.dialogs.value)
                    assertEquals(listOf(perm), s.scriptPermissions.value)
                    assertEquals(2, s.unreadNotificationCount.value)

                    val dialogNotif = s.notifications.value.first { it.referenceId == s.scriptDialogRefId(dialog) }
                    val permNotif = s.notifications.value.first { it.referenceId == s.scriptPermissionRefId(perm) }
                    assertEquals(NotificationStatus.UNREAD, dialogNotif.status)
                    assertEquals(NotificationStatus.UNREAD, permNotif.status)
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }

    @Test fun regionCrossingPreservesSeatedVehicleAndWornAttachmentPromptsWhilePruningWorldPrompts() = runBlocking {
        FakeSim("West", 1000, 1001).use { west ->
            FakeSim("East", 1001, 1001).use { east ->
                val sc = scope()
                val s = createTestViewerSession(http = noHttp, scope = sc)
                try {
                    s.connect(login(west))
                    val _ = s.region.awaitStateValue(what = "West region") { it?.takeIf { r -> r.name == "West" } }

                    val vehicleRootId = UUID.fromString("10000000-0000-4000-8000-000000000301")
                    val vehicleChildId = UUID.fromString("10000000-0000-4000-8000-000000000302")
                    val bodyAttachId = UUID.fromString("10000000-0000-4000-8000-000000000303")
                    val worldObjId = UUID.fromString("10000000-0000-4000-8000-000000000304")
                    val permItemId = UUID.fromString("10000000-0000-4000-8000-000000000305")

                    s.scene.putForTest(
                        SimObject(
                            localId = 700L,
                            fullId = vehicleRootId,
                            parentId = 0L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 701L,
                            fullId = vehicleChildId,
                            parentId = 700L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 1L,
                            fullId = west.agent,
                            parentId = 700L,
                            pcode = PCode.AVATAR,
                            attachmentPoint = 0,
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 702L,
                            fullId = bodyAttachId,
                            parentId = 1L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 1, // Chest
                        ),
                    )
                    s.scene.putForTest(
                        SimObject(
                            localId = 703L,
                            fullId = worldObjId,
                            parentId = 0L,
                            pcode = PCode.PRIM,
                            attachmentPoint = 0,
                        ),
                    )

                    assertTrue(s.sitOn(vehicleRootId))
                    val sitResp = WireWriter()
                        .uuid(vehicleRootId)
                        .bool(false)
                        .vec3(0f, 0f, 0.5f)
                        .quat(0f, 0f, 0f)
                        .vec3(0f, -3f, 1.5f)
                        .vec3(0f, 1f, 0.5f)
                        .bool(false)
                        .toByteArray()
                    west.inject(Outgoing(Msg.AvatarSitResponse, sitResp, true))
                    val _ = s.isSeated.awaitState(what = "avatar seated on vehicle") { it }

                    fun dialogFor(id: UUID, name: String, channel: Int): ByteArray = WireWriter()
                        .uuid(id).str1("Driver").str1("Owner").str1(name).str2("Menu").s32(channel).uuid(image)
                        .u8(1).str1("OK")
                        .toByteArray()

                    fun permFor(taskId: UUID, name: String): ByteArray = WireWriter()
                        .uuid(taskId).uuid(permItemId).str1(name).str1("Owner").s32(ScriptPermissionPrompt.PERM_TAKE_CONTROLS)
                        .toByteArray()

                    west.inject(Outgoing(Msg.ScriptDialog, dialogFor(vehicleRootId, "Speedboat", -30), true))
                    west.inject(Outgoing(Msg.ScriptDialog, dialogFor(vehicleChildId, "Dashboard", -31), true))
                    west.inject(Outgoing(Msg.ScriptDialog, dialogFor(bodyAttachId, "Life Jacket", -32), true))
                    west.inject(Outgoing(Msg.ScriptDialog, dialogFor(worldObjId, "Pier Sign", -33), true))
                    west.inject(Outgoing(Msg.ScriptQuestion, permFor(vehicleRootId, "Speedboat"), true))
                    west.inject(Outgoing(Msg.ScriptQuestion, permFor(worldObjId, "Pier Sign"), true))

                    val queuedDialogs = s.dialogs.awaitState(what = "4 dialogs queued before crossing") { it.size == 4 }
                    val queuedPerms = s.scriptPermissions.awaitState(what = "2 permissions queued before crossing") { it.size == 2 }
                    val _ = s.notifications.awaitState(what = "6 notifications recorded before crossing") { it.size == 6 }
                    val _ = s.unreadNotificationCount.awaitState(what = "6 unread notifications before crossing") { it == 6 }
                    val worldDialogRef = s.scriptDialogRefId(queuedDialogs.first { it.objectId == worldObjId })
                    val worldPermRef = s.scriptPermissionRefId(queuedPerms.first { it.taskId == worldObjId })

                    s.enterSimulator(
                        ip = "127.0.0.1",
                        port = east.socket.localPort,
                        seedCapability = "",
                        clearFlight = false,
                        isRegionCrossing = true,
                        startCapabilities = false,
                    )

                    assertEquals(
                        setOf(vehicleRootId, vehicleChildId, bodyAttachId),
                        s.dialogs.value.map { it.objectId }.toSet(),
                    )
                    assertEquals(
                        listOf(vehicleRootId),
                        s.scriptPermissions.value.map { it.taskId },
                    )

                    val expiredWorldDialog = s.notifications.value.first { it.referenceId == worldDialogRef }
                    val expiredWorldPerm = s.notifications.value.first { it.referenceId == worldPermRef }
                    assertEquals(NotificationStatus.EXPIRED, expiredWorldDialog.status)
                    assertEquals("Expired (left region)", expiredWorldDialog.resolutionSummary)
                    assertEquals(NotificationStatus.EXPIRED, expiredWorldPerm.status)
                    assertEquals("Expired (left region)", expiredWorldPerm.resolutionSummary)
                    assertEquals(4, s.unreadNotificationCount.value)
                } finally {
                    s.logout()
                    sc.cancel()
                }
            }
        }
    }
}
