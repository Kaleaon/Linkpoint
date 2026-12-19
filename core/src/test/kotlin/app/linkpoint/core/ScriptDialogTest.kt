package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ScriptDialog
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
    ): ByteArray {
        val w = WireWriter().uuid(obj).str1("Object").str1("Owner").str1(objectName).str2(message).s32(channel).uuid(image).u8(buttons.size)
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
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf("Open", "Close")), true))
            sim.inject(Outgoing(Msg.ScriptDialog, dialogBody(listOf("Red"), channel = -77, objectName = "Paint", message = "Colour?"), true))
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

            // Buttons are not an answer to a text box, and empty text is not an answer either.
            assertFalse(s.answerDialog(dialog, 0))
            assertFalse(s.answerDialogText(dialog, ""))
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

            val received = mutableListOf<ScriptTeleportRequestEvent>()
            val collector = launch(Dispatchers.Unconfined) {
                s.scriptTeleportRequests.collect { received += it }
            }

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

            val event = withTimeout(5_000L) {
                while (received.isEmpty()) delay(20)
                received.first()
            }
            assertEquals(1, received.size)
            assertEquals("Venue Kiosk", event.objectName)
            assertEquals("Da Boom", event.simName)
            assertEquals(128, event.x)
            assertEquals(65, event.y)
            assertEquals(25, event.z)
            assertEquals("Da Boom", event.toSlurlDestination().region)

            collector.cancel()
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
}
