package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.SimObject
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BuildStudioTaskNotecardComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootFolderId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val landmarksFolderId = UUID.fromString("00000000-0000-4000-8000-000000000003")

    private data class CopyFromNotecardCall(
        val notecardItemId: UUID,
        val objectId: UUID,
        val embeddedItemId: UUID,
        val folderId: UUID,
    )

    private class TaskNotecardSim(
        val taskId: UUID,
        val taskInventoryText: String,
        val notecardBytes: ByteArray,
        val landmarksFolderId: UUID,
        val denyFirstTransfer: Boolean = false,
    ) : Closeable {
        val agentId: UUID = UUID.randomUUID()
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 50 }
        val transferAttempts = AtomicInteger(0)
        val copyCalls = CopyOnWriteArrayList<CopyFromNotecardCall>()

        @Volatile
        private var running = true

        @Volatile
        private var client: SocketAddress? = null
        private var seq = 0

        private val thread = Thread {
            val buf = ByteArray(2048)
            while (running) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    return@Thread
                }
                client = dp.socketAddress
                val p = PacketCodec.decode(buf, dp.length)
                if (p.reliable) send(Messages.packetAck(listOf(p.sequence)))
                when (p.messageId) {
                    Msg.CompleteAgentMovement -> {
                        send(
                            Outgoing(
                                Msg.AgentMovementComplete,
                                WireWriter().uuid(agentId).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1001L * 256L)).u32(0).u16(0).toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter().u32(0).u8(13).str1("NotecardSim").uuid(UUID.randomUUID())
                                    .bool(false).f32(20f).f32(1f).uuid(UUID.randomUUID())
                                    .also { w ->
                                        repeat(4) { w.uuid(UUID(0, 0)) }
                                        repeat(4) { w.uuid(UUID(9, it.toLong())) }
                                        repeat(4) { w.f32(10f + it) }
                                        repeat(4) { w.f32(40f) }
                                    }.toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                    }

                    Msg.RequestTaskInventory -> {
                        send(
                            Outgoing(
                                Msg.ReplyTaskInventory,
                                WireWriter().uuid(taskId).s16(1).str1("inv_$taskId.txt").toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.RequestXfer -> {
                        val r = WireReader(p.body)
                        val xferId = r.u64()
                        val rawBytes = taskInventoryText.toByteArray(Charsets.UTF_8)
                        val pkt0 = WireWriter().u32(rawBytes.size.toLong()).bytes(rawBytes).toByteArray()
                        send(
                            Outgoing(
                                Msg.SendXferPacket,
                                WireWriter().u64(xferId).u32(0x80000000L).bin2(pkt0).toByteArray(),
                                true,
                            ),
                        )
                    }

                    Msg.TransferRequest -> {
                        val r = WireReader(p.body)
                        val transferId = r.uuid()
                        val channelType = r.s32()
                        val _ = r.s32() // sourceType
                        val _ = r.f32() // priority
                        val _ = r.bin2() // params
                        val attempt = transferAttempts.incrementAndGet()
                        if (denyFirstTransfer && attempt == 1) {
                            send(
                                Messages.transferInfo(
                                    transferId = transferId,
                                    channelType = channelType,
                                    status = Messages.TRANSFER_STATUS_INSUFFICIENT_PERMISSIONS,
                                    size = 0,
                                ),
                                zero = true,
                            )
                        } else {
                            send(
                                Messages.transferInfo(
                                    transferId = transferId,
                                    channelType = channelType,
                                    status = Messages.TRANSFER_STATUS_OK,
                                    size = notecardBytes.size,
                                ),
                                zero = true,
                            )
                            send(
                                Messages.transferPacket(
                                    transferId = transferId,
                                    channelType = channelType,
                                    packet = 0,
                                    status = Messages.TRANSFER_STATUS_DONE,
                                    data = notecardBytes,
                                ),
                            )
                        }
                    }

                    Msg.CopyInventoryFromNotecard -> {
                        val r = WireReader(p.body)
                        val _ = r.uuid() // agentId
                        val _ = r.uuid() // sessionId
                        val notecardItemId = r.uuid()
                        val objectId = r.uuid()
                        val count = r.u8()
                        if (count > 0) {
                            val embeddedItemId = r.uuid()
                            val folderId = r.uuid()
                            copyCalls += CopyFromNotecardCall(
                                notecardItemId = notecardItemId,
                                objectId = objectId,
                                embeddedItemId = embeddedItemId,
                                folderId = folderId,
                            )
                            val copiedItemId = UUID.randomUUID()
                            val bulkBody = WireWriter()
                                .uuid(agentId)
                                .uuid(UUID.randomUUID())
                                .u8(0) // FolderData count
                                .u8(1) // ItemData count
                                .uuid(copiedItemId)
                                .u32(0L) // callbackId
                                .uuid(landmarksFolderId)
                                .uuid(agentId)
                                .uuid(agentId)
                                .uuid(Messages.NULL_UUID)
                                .u32(0x7fffffffL)
                                .u32(0x7fffffffL)
                                .u32(0L)
                                .u32(0L)
                                .u32(0x00082000L)
                                .bool(false)
                                .uuid(UUID.randomUUID())
                                .u8(3) // landmark
                                .u8(3)
                                .u32(0L)
                                .u8(0)
                                .s32(0)
                                .str1("Autumn Plaza Landmark")
                                .str1("Main entrance")
                                .s32(1700000000)
                                .u32(0L)
                                .toByteArray()
                            send(Outgoing(Msg.BulkUpdateInventory, bulkBody, true))
                        }
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agentId).uuid(UUID.randomUUID()).u8(0).toByteArray(),
                                true,
                            ),
                        )
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        @Synchronized
        fun send(out: Outgoing, zero: Boolean = false) {
            val dest = client ?: return
            val flags = if (out.reliable) PacketFlags.RELIABLE else 0
            val s = ++seq
            val bytes = if (zero) {
                PacketCodec.encodeZeroCoded(s, flags, out.id, out.body)
            } else {
                PacketCodec.encode(s, flags, out.id, out.body)
            }
            socket.send(DatagramPacket(bytes, bytes.size, dest))
        }

        override fun close() {
            running = false
            socket.close()
            thread.join(1000)
        }
    }

    private fun loginResult(sim: TaskNotecardSim) = LoginResult(
        agentId = sim.agentId.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 77,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Builder",
        lastName = "Reader",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootFolderId.toString(),
        inventorySkeleton = listOf(
            InventoryFolder(rootFolderId, UUID(0, 0), "My Inventory", 8, 1),
            InventoryFolder(landmarksFolderId, rootFolderId, "Landmarks", 3, 1),
        ),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun maskedNotecardInventoryText(objId: UUID, notecardItemId: UUID, name: String): String = """
        inv_object	0
        {
        	obj_id	$objId
        }
        inv_item	0
        {
        	item_id	$notecardItemId
        	parent_id	$objId
        	type	notecard
        	inv_type	notecard
        	flags	00000000
        	name	$name|
        	desc	Masked prim notecard|
        	asset_id	00000000-0000-0000-0000-000000000000
        	owner_mask	7fffffff
        	next_mask	00008000
        }
    """.trimIndent()

    private fun notecardPayloadBytes(embeddedItemId: UUID): ByteArray {
        val bodyText = "Grab \uDBC0\uDC00 and visit secondlife://Autumn%20Plaza/128/64/25"
        val bodyBytes = bodyText.toByteArray(Charsets.UTF_8)
        return buildString {
            append("Linden text version 2\n")
            append("{\n")
            append("LLEmbeddedItems version 1\n")
            append("{\n")
            append("count 1\n")
            append("{\n")
            append("\text_char index 0\n")
            append("\tinv_item\t0\n")
            append("\t{\n")
            append("\t\titem_id\t$embeddedItemId\n")
            append("\t\tparent_id\t00000000-0000-0000-0000-000000000000\n")
            append("\t\ttype\tlndmrk\n")
            append("\t\tinv_type\tlndmrk\n")
            append("\t\tname\tAutumn Plaza Landmark|\n")
            append("\t\tdesc\tMain entrance|\n")
            append("\t}\n")
            append("}\n")
            append("}\n")
            append("Text length ${bodyBytes.size}\n")
            append(bodyText)
            append("}\n")
        }.toByteArray(Charsets.UTF_8)
    }

    @Test
    fun maskedPrimNotecardShowsReadButtonOpensSheetCopiesTaskScopedItemAndTeleportsSlurl() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = ViewerHost(app = app, initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val objId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val notecardItemId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val embeddedItemId = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val selected = SimObject(localId = 42L, fullId = objId)

        TaskNotecardSim(
            taskId = objId,
            taskInventoryText = maskedNotecardInventoryText(objId, notecardItemId, "Event Info"),
            notecardBytes = notecardPayloadBytes(embeddedItemId),
            landmarksFolderId = landmarksFolderId,
        ).use { sim ->
            runBlocking(Dispatchers.IO) {
                host.session.connect(loginResult(sim))
            }
            try {
                composeRule.setContent {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        BuildStudioSheet(
                            host = host,
                            selectedObject = selected,
                            initialTab = BuildStudioTab.CONTENTS,
                            onClose = {},
                        )
                    }
                }

                // Wait for task inventory Xfer to populate the masked notecard (assetId == null).
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag("contents_read_notecard").fetchSemanticsNodes().isNotEmpty()
                }
                val loadedItem = host.session.taskInventories.value[objId]?.firstOrNull { it.itemId == notecardItemId }
                assertNotNull("Expected masked notecard in task inventory", loadedItem)
                assertEquals(null, loadedItem?.assetId)

                val _ = composeRule.onNodeWithTag("contents_read_notecard")
                    .performScrollTo()
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()

                // NotecardReaderBottomSheet opens and renders cleaned body text, attachment, and SLURL chip.
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag("notecard_reader_body_text").fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.waitForIdle()
                val _ = composeRule.onNodeWithTag("inventory_notecard_reader_modal").assertIsDisplayed()
                composeRule.onNodeWithTag("inventory_notecard_edit_button").assertDoesNotExist()
                val _ = composeRule.onNodeWithTag("notecard_reader_body_text")
                    .performScrollTo()
                    .assertTextContains("Grab [Autumn Plaza Landmark]", substring = true)
                val _ = composeRule.onNodeWithTag("notecard_attachment_row_0")
                    .performScrollTo()
                    .assertIsDisplayed()

                // Copy embedded item and verify task-scoped CopyInventoryFromNotecard uses objectId = objId.
                val _ = composeRule.onNodeWithTag("notecard_attachment_copy_button_0")
                    .performScrollTo()
                    .performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntil(timeoutMillis = 5_000L) { sim.copyCalls.isNotEmpty() }
                assertEquals(1, sim.copyCalls.size)
                assertEquals(notecardItemId, sim.copyCalls[0].notecardItemId)
                assertEquals(objId, sim.copyCalls[0].objectId)
                assertEquals(embeddedItemId, sim.copyCalls[0].embeddedItemId)
                assertEquals(landmarksFolderId, sim.copyCalls[0].folderId)

                // Tap SLURL chip and verify host.pendingTeleportPrompt receives the destination.
                val _ = composeRule.onNodeWithText("TP: Autumn Plaza (128, 64, 25)")
                    .performScrollTo()
                    .performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitForIdle()
                val prompt = host.pendingTeleportPrompt.value
                assertNotNull("Expected pendingTeleportPrompt to be populated", prompt)
                assertEquals("Autumn Plaza", prompt?.region)
                assertEquals(128, prompt?.x)
                assertEquals(64, prompt?.y)
                assertEquals(25, prompt?.z)
                composeRule.onNodeWithTag("inventory_notecard_reader_modal").assertDoesNotExist()
            } finally {
                runBlocking(Dispatchers.IO) {
                    host.session.logout()
                }
            }
        }
    }

    @Test
    fun permissionDenialShowsErrorWithRetryAndChangingSelectedObjectClearsOpenNotecard() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = ViewerHost(app = app, initialEndpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        val objId1 = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val objId2 = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val notecardItemId = UUID.fromString("66666666-6666-4666-8666-666666666666")
        val embeddedItemId = UUID.fromString("77777777-7777-4777-8777-777777777777")
        var selectedObject by mutableStateOf(SimObject(localId = 51L, fullId = objId1))

        TaskNotecardSim(
            taskId = objId1,
            taskInventoryText = maskedNotecardInventoryText(objId1, notecardItemId, "Restricted Card"),
            notecardBytes = notecardPayloadBytes(embeddedItemId),
            landmarksFolderId = landmarksFolderId,
            denyFirstTransfer = true,
        ).use { sim ->
            runBlocking(Dispatchers.IO) {
                host.session.connect(loginResult(sim))
            }
            try {
                composeRule.setContent {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        BuildStudioSheet(
                            host = host,
                            selectedObject = selectedObject,
                            initialTab = BuildStudioTab.CONTENTS,
                            onClose = {},
                        )
                    }
                }

                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag("contents_read_notecard").fetchSemanticsNodes().isNotEmpty()
                }
                val _ = composeRule.onNodeWithTag("contents_read_notecard")
                    .performScrollTo()
                    .performClick()

                // First attempt fails with simulator permission denial and shows Retry.
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag("inventory_notecard_retry_button").fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.waitForIdle()
                assertTrue(
                    "Expected permission denial message in reader sheet",
                    composeRule.onAllNodesWithText("insufficient permissions", substring = true, ignoreCase = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty(),
                )

                // Retry succeeds and loads the notecard body.
                val _ = composeRule.onNodeWithTag("inventory_notecard_retry_button")
                    .performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag("notecard_reader_body_text").fetchSemanticsNodes().isNotEmpty()
                }
                assertEquals(2, sim.transferAttempts.get())

                // Switching selectedObject clears the open notecard so copies never target a stale objectId.
                composeRule.runOnUiThread {
                    selectedObject = SimObject(localId = 52L, fullId = objId2)
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("inventory_notecard_reader_modal").assertDoesNotExist()
            } finally {
                runBlocking(Dispatchers.IO) {
                    host.session.logout()
                }
            }
        }
    }
}
