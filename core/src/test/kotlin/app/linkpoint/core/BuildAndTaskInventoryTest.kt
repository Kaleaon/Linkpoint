package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.model.TaskInventoryParser
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class BuildAndTaskInventoryTest {
    @Test
    fun textureEntrySerializeRoundTripsDefaultAndPerFaceOverrides() {
        val texDefault = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val texFace2 = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val defFace = FaceAppearance(
            textureId = texDefault,
            color = floatArrayOf(0.8f, 0.5f, 0.2f, 1.0f),
            repeatU = 2.5f,
            repeatV = 1.25f,
            glow = 0.2f,
            offsetU = 0.1f,
            offsetV = -0.25f,
            rotation = 0.5f,
            fullbright = false,
        )
        val face2 = FaceAppearance(
            textureId = texFace2,
            color = floatArrayOf(0.2f, 0.9f, 0.4f, 0.7f),
            repeatU = 4.0f,
            repeatV = 3.0f,
            glow = 0.75f,
            offsetU = -0.5f,
            offsetV = 0.5f,
            rotation = 1.5f,
            fullbright = true,
        )
        val te = TextureEntry(defFace, mapOf(2 to face2))
        val encoded = te.serialize()
        val parsed = TextureEntry.parse(encoded)
        assertNotNull(parsed)
        parsed!!

        assertEquals(texDefault, parsed.default.textureId)
        assertEquals(2.5f, parsed.default.repeatU, 1e-4f)
        assertEquals(1.25f, parsed.default.repeatV, 1e-4f)
        assertEquals(0.2f, parsed.default.glow, 0.01f)
        assertEquals(0.1f, parsed.default.offsetU, 1e-3f)
        assertEquals(-0.25f, parsed.default.offsetV, 1e-3f)
        assertFalse(parsed.default.fullbright)

        val parsedFace2 = parsed.face(2)
        assertEquals(texFace2, parsedFace2.textureId)
        assertEquals(4.0f, parsedFace2.repeatU, 1e-4f)
        assertEquals(3.0f, parsedFace2.repeatV, 1e-4f)
        assertEquals(0.75f, parsedFace2.glow, 0.01f)
        assertEquals(-0.5f, parsedFace2.offsetU, 1e-3f)
        assertEquals(0.5f, parsedFace2.offsetV, 1e-3f)
        assertTrue(parsedFace2.fullbright)
        assertEquals(0.2f, parsedFace2.color[0], 0.01f)
        assertEquals(0.9f, parsedFace2.color[1], 0.01f)
        assertEquals(0.4f, parsedFace2.color[2], 0.01f)
        assertEquals(0.7f, parsedFace2.color[3], 0.01f)
    }

    @Test
    fun textureEntrySerializeRoundTripsHighBakedFaceIndices40To44() {
        val defaultFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val highFaceTextures = mapOf(
            40 to UUID.fromString("40404040-0000-0000-0000-000000000040"),
            41 to UUID.fromString("41414141-0000-0000-0000-000000000041"),
            42 to UUID.fromString("42424242-0000-0000-0000-000000000042"),
            43 to UUID.fromString("43434343-0000-0000-0000-000000000043"),
            44 to UUID.fromString("44444444-0000-0000-0000-000000000044"),
            62 to UUID.fromString("62626262-0000-0000-0000-000000000062"),
        )
        val te = TextureEntry(
            defaultFace,
            highFaceTextures.mapValues { (_, texId) ->
                FaceAppearance(
                    textureId = texId,
                    color = floatArrayOf(1f, 1f, 1f, 1f),
                    repeatU = 1f,
                    repeatV = 1f,
                    glow = 0f,
                )
            },
        )
        val encoded = te.serialize()
        val parsed = TextureEntry.parse(encoded)
        assertNotNull(parsed)
        parsed!!

        assertEquals(FaceAppearance.BLANK_ID, parsed.default.textureId)
        assertEquals(highFaceTextures.keys, parsed.explicitFaces)
        for ((faceIdx, expectedTex) in highFaceTextures) {
            assertEquals("Round-trip mismatch for face $faceIdx", expectedTex, parsed.face(faceIdx).textureId)
        }
    }

    @Test
    fun taskInventoryParserParsesScriptsNotecardsAndPermissions() {
        val scriptId = UUID.fromString("12345678-1234-1234-1234-1234567890ab")
        val noteId = UUID.fromString("abcdef01-2345-6789-abcd-ef0123456789")
        val assetId = UUID.fromString("99999999-8888-7777-6666-555555555555")
        val raw = """
            inv_object	0
            {
            	obj_id	00000000-0000-0000-0000-000000000001
            }
            inv_item	0
            {
            	item_id	$noteId
            	parent_id	00000000-0000-0000-0000-000000000001
            	type	notecard
            	inv_type	notecard
            	flags	00000000
            	name	Welcome Guide|
            	desc	Read me first|
            	asset_id	$assetId
            	owner_mask	7fffffff
            	next_mask	00008000
            }
            inv_item	0
            {
            	item_id	$scriptId
            	parent_id	00000000-0000-0000-0000-000000000001
            	type	lsltext
            	inv_type	lsl
            	flags	00000001
            	name	Alpha Script|
            	desc	Auto spin|
            	asset_id	00000000-0000-0000-0000-000000000000
            	owner_mask	7fffffff
            	next_mask	0000c000
            }
        """.trimIndent()

        val items = TaskInventoryParser.parse(raw)
        assertEquals(2, items.size)
        // Scripts sort ahead of non-scripts
        assertTrue(items[0].isScript)
        assertEquals("Alpha Script", items[0].name)
        assertEquals(10, items[0].assetType)
        assertEquals(null, items[0].assetId)
        assertEquals(0x0000c000L, items[0].nextOwnerMask)

        assertTrue(items[1].isNotecard)
        assertEquals("Welcome Guide", items[1].name)
        assertEquals("Read me first", items[1].description)
        assertEquals(assetId, items[1].assetId)
    }

    @Test
    fun taskInventoryParserExtractsNextOwnerMaskFromSecondLifeFormat() {
        val copyItemId = UUID.randomUUID()
        val noCopyItemId = UUID.randomUUID()
        val raw = """
            inv_object	0
            {
            	obj_id	00000000-0000-0000-0000-000000000001
            }
            inv_item	0
            {
            	item_id	$copyItemId
            	parent_id	00000000-0000-0000-0000-000000000001
            	type	object
            	inv_type	object
            	name	Copyable Jacket|
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	0008e000
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	0000c000
            	}
            }
            inv_item	0
            {
            	item_id	$noCopyItemId
            	parent_id	00000000-0000-0000-0000-000000000001
            	type	object
            	inv_type	object
            	name	No-Copy Hat|
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	00082000
            		next_owner_mask	00002000
            	}
            }
        """.trimIndent()

        val byId = TaskInventoryParser.parse(raw).associateBy { it.itemId }
        assertEquals(2, byId.size)
        assertEquals(0x0008e000L, byId.getValue(copyItemId).ownerMask)
        assertEquals(0x0000c000L, byId.getValue(copyItemId).nextOwnerMask)
        assertEquals(0x00082000L, byId.getValue(noCopyItemId).ownerMask)
        assertEquals(0x00002000L, byId.getValue(noCopyItemId).nextOwnerMask)
    }

    @Test
    fun objectBuildAndTaskInventoryMessagesEncodeAndDecode() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val objId = UUID.randomUUID()
        val itemId = UUID.randomUUID()

        val shapeOut = Messages.objectShape(agentId, sessionId, 42L, PrimParams(pathCurve = 32, profileCurve = 5, profileHollow = 0.5f))
        assertEquals(Msg.ObjectShape, shapeOut.id)
        val sr = WireReader(shapeOut.body)
        assertEquals(agentId, sr.uuid())
        assertEquals(sessionId, sr.uuid())
        assertEquals(1, sr.u8())
        assertEquals(42L, sr.u32())
        assertEquals(32, sr.u8())
        assertEquals(5, sr.u8())

        val flagOut = Messages.objectFlagUpdate(agentId, sessionId, 42L, usePhysics = true, isTemporary = false, isPhantom = true, castShadows = true)
        assertEquals(Msg.ObjectFlagUpdate, flagOut.id)
        val fr = WireReader(flagOut.body)
        fr.uuid()
        fr.uuid()
        assertEquals(42L, fr.u32())
        assertTrue(fr.bool())
        assertFalse(fr.bool())
        assertTrue(fr.bool())
        assertTrue(fr.bool())

        val teBytes = TextureEntry(
            FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
            emptyMap(),
        ).serialize()
        val imgOut = Messages.objectImage(agentId, sessionId, 42L, teBytes, "https://example.org")
        assertEquals(Msg.ObjectImage, imgOut.id)
        val ir = WireReader(imgOut.body)
        ir.uuid()
        ir.uuid()
        assertEquals(1, ir.u8())
        assertEquals(42L, ir.u32())
        assertEquals("https://example.org", ir.str1())
        assertArrayEquals(teBytes, ir.bin2())

        val dupOut = Messages.objectDuplicate(agentId, sessionId, listOf(42L), Vec3(1f, 0f, 0f))
        assertEquals(Msg.ObjectDuplicate, dupOut.id)

        val replyTaskBytes = app.linkpoint.core.net.WireWriter()
            .uuid(objId).s16(7).str1("inv_test.txt").toByteArray()
        val replyTask = Messages.parse(Msg.ReplyTaskInventory, replyTaskBytes) as Incoming.ReplyTaskInventory
        assertEquals(objId, replyTask.taskId)
        assertEquals(7, replyTask.serial)
        assertEquals("inv_test.txt", replyTask.filename)

        val scriptReplyBytes = app.linkpoint.core.net.WireWriter()
            .uuid(objId).uuid(itemId).bool(true).bool(true).toByteArray()
        val scriptReply = Messages.parse(Msg.ScriptRunningReply, scriptReplyBytes) as Incoming.ScriptRunningReply
        assertEquals(objId, scriptReply.objectId)
        assertEquals(itemId, scriptReply.itemId)
        assertTrue(scriptReply.running)
        assertTrue(scriptReply.mono)
    }

    @Test
    fun taskInventoryParserPreservesMetadataAcrossNestedPermissionsAndSaleInfoBlocks() {
        val jacketId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val jacketAsset = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val noteId = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val noteAsset = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val scriptId = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val scriptAsset = UUID.fromString("66666666-6666-4666-8666-666666666666")
        val ownerId = UUID.fromString("77777777-7777-4777-8777-777777777777")
        val taskId = UUID.fromString("88888888-8888-4888-8888-888888888888")

        val raw = """
            inv_object	0
            {
            	obj_id	$taskId
            	parent_id	00000000-0000-0000-0000-000000000000
            	type	category
            	name	Contents|
            }
            inv_item	0
            {
            	item_id	$jacketId
            	parent_id	$taskId
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		group_mask	00000000
            		everyone_mask	00000000
            		next_mask	00008000
            		creator_id	$ownerId
            		owner_id	$ownerId
            		last_owner_id	$ownerId
            		group_id	00000000-0000-0000-0000-000000000000
            	}
            	asset_id	$jacketAsset
            	type	clothing
            	inv_type	wearable
            	flags	00000000
            	sale_info	0
            	{
            		sale_type	not
            		sale_price	10
            	}
            	name	Cyberpunk Jacket|
            	desc	Mesh rigged jacket|
            	creation_date	1700000000
            }
            inv_item	0
            {
            	item_id	$noteId
            	parent_id	$taskId
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		group_mask	00000000
            		everyone_mask	00000000
            		next_mask	0000c000
            		creator_id	$ownerId
            		owner_id	$ownerId
            		last_owner_id	$ownerId
            		group_id	00000000-0000-0000-0000-000000000000
            	}
            	asset_id	$noteAsset
            	type	notecard
            	inv_type	notecard
            	flags	00000000
            	sale_info	0
            	{
            		sale_type	not
            		sale_price	0
            	}
            	name	Sizing Guide|
            	desc	Fit tips|
            	creation_date	1700000001
            }
            inv_item	0
            {
            	item_id	$scriptId
            	parent_id	$taskId
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		next_mask	0000e000
            	}
            	asset_id	$scriptAsset
            	type	lsltext
            	inv_type	lsl
            	flags	00000001
            	sale_info	0
            	{
            		sale_type	not
            		sale_price	0
            	}
            	name	Color HUD Driver|
            	desc	Texture switcher|
            	creation_date	1700000002
            }
        """.trimIndent()

        val items = TaskInventoryParser.parse(raw)
        assertEquals(3, items.size)

        // Scripts sort first, then alphabetical
        val script = items[0]
        assertTrue(script.isScript)
        assertEquals(scriptId, script.itemId)
        assertEquals("Color HUD Driver", script.name)
        assertEquals("Texture switcher", script.description)
        assertEquals(scriptAsset, script.assetId)
        assertEquals(10, script.assetType)
        assertEquals(10, script.invType)
        assertEquals(0x7fffffffL, script.ownerMask)
        assertEquals(0x0000e000L, script.nextOwnerMask)

        val jacket = items[1]
        assertEquals(jacketId, jacket.itemId)
        assertEquals("Cyberpunk Jacket", jacket.name)
        assertEquals("Mesh rigged jacket", jacket.description)
        assertEquals(jacketAsset, jacket.assetId)
        assertEquals(5, jacket.assetType)
        assertEquals(18, jacket.invType)
        assertEquals(0x00008000L, jacket.nextOwnerMask)

        val note = items[2]
        assertTrue(note.isNotecard)
        assertEquals(noteId, note.itemId)
        assertEquals("Sizing Guide", note.name)
        assertEquals("Fit tips", note.description)
        assertEquals(noteAsset, note.assetId)
        assertEquals(7, note.assetType)
        assertEquals(7, note.invType)
        assertEquals(0x0000c000L, note.nextOwnerMask)
    }

    private data class TaskInventoryTypeCase(
        val assetTypeToken: String,
        val invTypeToken: String,
        val expectedAssetType: Int,
        val expectedInvType: Int,
        val expectedTypeLabel: String,
    )

    @Test
    fun taskInventoryParserMapsStringAndIntegerInvTypes() {
        val cases = listOf(
            TaskInventoryTypeCase("texture", "texture", 0, 0, "Texture"),
            TaskInventoryTypeCase("sound", "sound", 1, 1, "Sound"),
            TaskInventoryTypeCase("landmark", "landmark", 3, 3, "Landmark"),
            TaskInventoryTypeCase("lndmrk", "lndmrk", 3, 3, "Landmark"),
            TaskInventoryTypeCase("LNDMRK", "LnDmRk", 3, 3, "Landmark"),
            TaskInventoryTypeCase("3", "3", 3, 3, "Landmark"),
            TaskInventoryTypeCase("clothing", "clothing", 5, 18, "Clothing"),
            TaskInventoryTypeCase("object", "object", 6, 6, "Object"),
            TaskInventoryTypeCase("notecard", "notecard", 7, 7, "Notecard"),
            TaskInventoryTypeCase("lsltext", "lsl", 10, 10, "LSL Script"),
            TaskInventoryTypeCase("bodypart", "bodypart", 13, 18, "Body Part"),
            TaskInventoryTypeCase("animation", "animation", 20, 19, "Animation"),
            TaskInventoryTypeCase("animatn", "animatn", 20, 19, "Animation"),
            TaskInventoryTypeCase("AnImAtN", "ANIMATN", 20, 19, "Animation"),
            TaskInventoryTypeCase("20", "19", 20, 19, "Animation"),
            TaskInventoryTypeCase("gesture", "gesture", 21, 20, "Gesture"),
            TaskInventoryTypeCase("mesh", "mesh", 49, 22, "Mesh"),
            TaskInventoryTypeCase("settings", "settings", 56, 25, "Settings"),
            TaskInventoryTypeCase("mesh", "22", 49, 22, "Mesh"),
            TaskInventoryTypeCase("unknown_type", "unknown_inv_type", -1, -1, "Asset (-1)"),
        )
        val raw = buildString {
            cases.forEachIndexed { idx, testCase ->
                val id = UUID(0L, (idx + 1).toLong())
                val assetId = UUID(1L, (idx + 1).toLong())
                appendLine("inv_item\t0")
                appendLine("{")
                appendLine("\titem_id\t$id")
                appendLine("\tasset_id\t$assetId")
                appendLine("\ttype\t${testCase.assetTypeToken}")
                appendLine("\tinv_type\t${testCase.invTypeToken}")
                appendLine("\tname\tItem_${idx.toString().padStart(2, '0')}|")
                appendLine("\tdesc\tDesc_$idx|")
                appendLine("}")
            }
        }
        val items = TaskInventoryParser.parse(raw).associateBy { it.itemId }
        assertEquals(cases.size, items.size)
        cases.forEachIndexed { idx, testCase ->
            val id = UUID(0L, (idx + 1).toLong())
            val parsed = items[id]
            assertNotNull("Missing parsed item for type=${testCase.assetTypeToken}, inv_type=${testCase.invTypeToken}", parsed)
            assertEquals("Unexpected assetType for '${testCase.assetTypeToken}'", testCase.expectedAssetType, parsed!!.assetType)
            assertEquals("Unexpected invType for '${testCase.invTypeToken}'", testCase.expectedInvType, parsed.invType)
            assertEquals("Unexpected typeLabel for '${testCase.assetTypeToken}'", testCase.expectedTypeLabel, parsed.typeLabel)
        }
    }

    @Test
    fun objectPermissionsAndObjectLinkEncodeWireFormatAccurately() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()

        val permOut = Messages.objectPermissions(
            agentId = agentId,
            sessionId = sessionId,
            localIds = listOf(1042L, 1043L),
            field = ObjectPermissionsLogic.FIELD_NEXT_OWNER,
            set = true,
            mask = ObjectPermissionsLogic.PERM_COPY,
            override = false,
        )
        assertEquals(Msg.ObjectPermissions, permOut.id)
        val pr = WireReader(permOut.body)
        assertEquals(agentId, pr.uuid())
        assertEquals(sessionId, pr.uuid())
        assertFalse(pr.bool()) // Override
        assertEquals(2, pr.u8()) // ObjectData count
        assertEquals(1042L, pr.u32())
        assertEquals(ObjectPermissionsLogic.FIELD_NEXT_OWNER, pr.u8())
        assertEquals(1, pr.u8()) // Set = true
        assertEquals(ObjectPermissionsLogic.PERM_COPY, pr.u32())
        assertEquals(1043L, pr.u32())
        assertEquals(ObjectPermissionsLogic.FIELD_NEXT_OWNER, pr.u8())
        assertEquals(1, pr.u8())
        assertEquals(ObjectPermissionsLogic.PERM_COPY, pr.u32())
        assertEquals(0, pr.remaining)

        val linkOut = Messages.objectLink(agentId, sessionId, listOf(1042L, 1043L, 1044L))
        assertEquals(Msg.ObjectLink, linkOut.id)
        val lr = WireReader(linkOut.body)
        assertEquals(agentId, lr.uuid())
        assertEquals(sessionId, lr.uuid())
        assertEquals(3, lr.u8())
        assertEquals(1042L, lr.u32()) // Root prim first
        assertEquals(1043L, lr.u32())
        assertEquals(1044L, lr.u32())
        assertEquals(0, lr.remaining)

        assertThrows(IllegalArgumentException::class.java) {
            Messages.objectLink(agentId, sessionId, listOf(1042L))
        }
    }

    @Test
    fun taskInventoryXferBuffersOutOfOrderPacketsAndConfirmsInSequence() = runBlocking {
        val taskId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val itemId = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val assetId = UUID.fromString("cccccccc-3333-4333-8333-333333333333")
        val payloadText = """
            inv_item	0
            {
            	item_id	$itemId
            	parent_id	$taskId
            	permissions 0
            	{
            		owner_mask	7fffffff
            		next_mask	00008000
            	}
            	asset_id	$assetId
            	type	object
            	inv_type	object
            	name	Reordered Box Item|
            	desc	Delivered out of order|
            }
        """.trimIndent()
        val payloadBytes = payloadText.toByteArray(Charsets.UTF_8)
        val split1 = payloadBytes.size / 3
        val split2 = (payloadBytes.size * 2) / 3
        val pkt0 = payloadBytes.copyOfRange(0, split1)
        val pkt1 = payloadBytes.copyOfRange(split1, split2)
        val pkt2 = payloadBytes.copyOfRange(split2, payloadBytes.size)

        TaskInvSim(
            taskId = taskId,
            onXferRequest = { sim, xferId ->
                // Send packets completely out of order: 2 (last), 1, then 0.
                sim.send(Messages.sendXferPacket(xferId, 2, pkt2, isLast = true, totalSizePrefix = null))
                sim.send(Messages.sendXferPacket(xferId, 1, pkt1, isLast = false, totalSizePrefix = null))
                sim.send(Messages.sendXferPacket(xferId, 0, pkt0, isLast = false, totalSizePrefix = payloadBytes.size))
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                session.requestTaskInventory(42L)
                val loaded =
                    session.taskInventoryStates.awaitStateValue(what = "Loaded task inventory") { states ->
                        states[taskId] as? TaskInventoryLoadState.Loaded
                    }
                assertEquals(1, loaded.items.size)
                assertEquals("Reordered Box Item", loaded.items[0].name)
                assertEquals("Delivered out of order", loaded.items[0].description)
                assertEquals(assetId, loaded.items[0].assetId)
                assertEquals(6, loaded.items[0].assetType)
                assertEquals(6, loaded.items[0].invType)
                assertEquals(loaded.items, session.taskInventories.value[taskId])

                val confirms =
                    sim.xferConfirmsSignal.awaitValue(what = "3 xfer confirms") {
                        sim.xferConfirms.takeIf { it.size >= 3 }
                    }
                assertEquals(listOf(0L, 1L, 2L), confirms.map { it.second })
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun taskInventoryXferAbortTransitionsStateToFailed() = runBlocking {
        val taskId = UUID.fromString("dddddddd-1111-4111-8111-111111111111")
        TaskInvSim(
            taskId = taskId,
            onXferRequest = { sim, xferId ->
                sim.send(Messages.abortXfer(xferId, -1))
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                session.requestTaskInventory(42L)
                val failed =
                    session.taskInventoryStates.awaitStateValue(what = "Failed task inventory (abort)") { states ->
                        states[taskId] as? TaskInventoryLoadState.Failed
                    }
                assertTrue(failed.reason.contains("abort", ignoreCase = true))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun taskInventoryXferShortPacketZeroTransitionsStateToFailed() = runBlocking {
        val taskId = UUID.fromString("eeeeeeee-1111-4111-8111-111111111111")
        TaskInvSim(
            taskId = taskId,
            onXferRequest = { sim, xferId ->
                sim.send(Messages.sendXferPacket(xferId, 0, byteArrayOf(0x01, 0x02), isLast = true, totalSizePrefix = null))
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                session.requestTaskInventory(42L)
                val failed =
                    session.taskInventoryStates.awaitStateValue(what = "Failed task inventory (truncated)") { states ->
                        states[taskId] as? TaskInventoryLoadState.Failed
                    }
                assertTrue(failed.reason.contains("truncated", ignoreCase = true))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun taskInventoryXferTimeoutTransitionsStateToFailed() = runBlocking {
        val taskId = UUID.fromString("ffffffff-1111-4111-8111-111111111111")
        TaskInvSim(
            taskId = taskId,
            onXferRequest = { _, _ ->
                // Simulator never sends SendXferPacket; client timeout must fail cleanly.
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.taskInventoryXferTimeoutMs = 150L
            try {
                session.connect(sim.login())
                session.requestTaskInventory(42L)
                val failed =
                    session.taskInventoryStates.awaitStateValue(what = "Failed task inventory (timeout)") { states ->
                        states[taskId] as? TaskInventoryLoadState.Failed
                    }
                assertTrue(failed.reason.contains("timed out", ignoreCase = true))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun taskInventoryXferRejectsOversizedDeclaredSizeAndAccumulatedPayload() = runBlocking {
        val taskIdDeclared = UUID.fromString("ffffffff-2222-4222-8222-222222222222")
        TaskInvSim(
            taskId = taskIdDeclared,
            onXferRequest = { sim, xferId ->
                // Packet 0 declares size larger than maxTaskInventoryXferBytes.
                sim.send(
                    Messages.sendXferPacket(
                        xferId = xferId,
                        packetNum = 0,
                        payload = "abc".toByteArray(Charsets.UTF_8),
                        isLast = true,
                        totalSizePrefix = 1024,
                    ),
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.maxTaskInventoryXferBytes = 64
            try {
                session.connect(sim.login())
                session.requestTaskInventory(43L)
                val failed = session.taskInventoryStates.awaitStateValue(what = "oversized task inventory failure") {
                    it[taskIdDeclared] as? TaskInventoryLoadState.Failed
                }
                assertTrue(failed.reason.contains("maximum allowed size", ignoreCase = true))
                assertTrue("Oversized packet 0 must not be confirmed", sim.xferConfirms.isEmpty())
            } finally {
                session.logout()
                sc.cancel()
            }
        }

        val taskIdAccum = UUID.fromString("ffffffff-3333-4333-8333-333333333333")
        TaskInvSim(
            taskId = taskIdAccum,
            onXferRequest = { sim, xferId ->
                sim.send(
                    Messages.sendXferPacket(
                        xferId = xferId,
                        packetNum = 0,
                        payload = ByteArray(24) { 'a'.code.toByte() },
                        isLast = false,
                        totalSizePrefix = 32,
                    ),
                )
                sim.send(
                    Messages.sendXferPacket(
                        xferId = xferId,
                        packetNum = 1,
                        payload = ByteArray(24) { 'b'.code.toByte() },
                        isLast = true,
                        totalSizePrefix = null,
                    ),
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            session.maxTaskInventoryXferBytes = 32
            try {
                session.connect(sim.login())
                session.requestTaskInventory(44L)
                val failed = session.taskInventoryStates.awaitStateValue(what = "accumulated oversized task inventory failure") {
                    it[taskIdAccum] as? TaskInventoryLoadState.Failed
                }
                assertTrue(failed.reason.contains("maximum allowed size", ignoreCase = true))
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    private val noHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private class TaskInvSim(
        val taskId: UUID,
        val onXferRequest: (TaskInvSim, Long) -> Unit = { _, _ -> },
        val onTransferRequest: ((TaskInvSim, UUID, Int, Int, ByteArray) -> Unit)? = null,
        val agent: UUID = UUID.randomUUID(),
    ) : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val xferConfirms = CopyOnWriteArrayList<Pair<Long, Long>>()
        val xferConfirmsSignal = TestSignal()

        @Volatile private var running = true

        @Volatile private var client: SocketAddress? = null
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
                                WireWriter().uuid(agent).uuid(UUID.randomUUID())
                                    .vec3(128f, 128f, 30f).vec3(1f, 0f, 0f)
                                    .u64((1000L * 256L shl 32) or (1001L * 256L)).u32(0).u16(0).toByteArray(),
                                true,
                            ),
                            zero = true,
                        )
                        send(
                            Outgoing(
                                Msg.RegionHandshake,
                                WireWriter().u32(0).u8(13).str1("Sandbox").uuid(UUID.randomUUID())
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
                        onXferRequest(this, xferId)
                    }

                    Msg.ConfirmXferPacket -> {
                        val r = WireReader(p.body)
                        xferConfirms += (r.u64() to r.u32())
                        xferConfirmsSignal.signal()
                    }

                    Msg.TransferRequest -> {
                        val r = WireReader(p.body)
                        val transferId = r.uuid()
                        val channelType = r.s32()
                        val sourceType = r.s32()
                        val _ = r.f32() // priority
                        val params = r.bin2()
                        onTransferRequest?.invoke(this, transferId, channelType, sourceType, params)
                    }

                    Msg.LogoutRequest -> {
                        send(
                            Outgoing(
                                Msg.LogoutReply,
                                WireWriter().uuid(agent).uuid(agent).u8(1).uuid(UUID(0, 0)).toByteArray(),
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

        fun login(seedCapability: String = "") = LoginResult(
            agentId = agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = "",
            circuitCode = 77,
            simIp = "127.0.0.1",
            simPort = socket.localPort,
            seedCapability = seedCapability,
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

    @Test
    fun rezScriptAndUpdateTaskInventoryEncodeWireFormatAndCapsRequestsUpdateScriptAgent() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val rezOut = Messages.rezScript(
            agentId = agentId,
            sessionId = sessionId,
            localId = 555L,
            groupId = groupId,
            enabled = true,
            name = "Door Script",
            description = "Opens door",
            creationDate = 1700000000,
        )
        assertEquals(Msg.RezScript, rezOut.id)
        val rr = WireReader(rezOut.body)
        assertEquals(agentId, rr.uuid())
        assertEquals(sessionId, rr.uuid())
        assertEquals(groupId, rr.uuid())
        assertEquals(555L, rr.u32())
        assertEquals(1, rr.u8()) // Enabled
        rr.uuid()
        rr.uuid() // ItemID, FolderID
        assertEquals(agentId, rr.uuid()) // CreatorID
        assertEquals(agentId, rr.uuid()) // OwnerID
        assertEquals(groupId, rr.uuid()) // GroupID
        rr.u32()
        rr.u32()
        rr.u32()
        rr.u32()
        rr.u32() // Masks
        assertFalse(rr.bool()) // GroupOwned
        rr.uuid() // TransactionID
        assertEquals(10, rr.u8()) // Type = LSL
        assertEquals(10, rr.u8()) // InvType = LSL
        assertEquals(0L, rr.u32()) // Flags
        assertEquals(0, rr.u8()) // SaleType
        assertEquals(0, rr.s32()) // SalePrice
        assertEquals("Door Script", rr.str1())
        assertEquals("Opens door", rr.str1())
        assertEquals(1700000000, rr.s32())
        rr.u32() // CRC
        assertEquals(0, rr.remaining)

        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Welcome Note",
            assetType = 7,
            invType = 7,
            description = "Info",
            assetId = UUID.randomUUID(),
            creationDate = 1700000123,
        )
        val updOut = Messages.updateTaskInventory(agentId, sessionId, 555L, item)
        assertEquals(Msg.UpdateTaskInventory, updOut.id)
        val ur = WireReader(updOut.body)
        assertEquals(agentId, ur.uuid())
        assertEquals(sessionId, ur.uuid())
        assertEquals(555L, ur.u32())
        assertEquals(0, ur.u8()) // Key
        assertEquals(item.id, ur.uuid())
        assertEquals(item.parentId, ur.uuid())
        assertEquals(agentId, ur.uuid())
        assertEquals(agentId, ur.uuid())
        assertEquals(item.groupId, ur.uuid())
        ur.u32()
        ur.u32()
        ur.u32()
        ur.u32()
        ur.u32()
        assertFalse(ur.bool())
        assertEquals(Messages.NULL_UUID, ur.uuid())
        assertEquals(7, ur.u8())
        assertEquals(7, ur.u8())
        assertEquals(0L, ur.u32())
        assertEquals(0, ur.u8())
        assertEquals(0, ur.s32())
        assertEquals("Welcome Note", ur.str1())
        assertEquals("Info", ur.str1())
        assertEquals(1700000123, ur.s32())
        val expectedCrc = InventoryItem.computeCrc32(
            itemId = item.id,
            parentId = item.parentId,
            creatorId = agentId,
            ownerId = agentId,
            lastOwnerId = item.lastOwnerId,
            groupId = item.groupId,
            baseMask = item.baseMask,
            ownerMask = item.ownerMask,
            everyoneMask = item.everyoneMask,
            groupMask = item.groupMask,
            nextOwnerMask = item.nextOwnerMask,
            assetId = item.assetId ?: Messages.NULL_UUID,
            assetType = item.assetType,
            invType = item.invType,
            flags = item.flags,
            salePrice = item.salePrice,
            saleType = item.saleType,
            creationDate = item.creationDate,
        )
        assertEquals(expectedCrc, ur.u32())
        assertEquals(0, ur.remaining)

        // When creatorId/ownerId are substituted, CRC32 must be recomputed even if item.crc32 was non-zero.
        val staleCrcItem = item.copy(crc32 = 0x12345678L)
        val staleCrcOut = Messages.updateTaskInventory(agentId, sessionId, 555L, staleCrcItem)
        val sr = WireReader(staleCrcOut.body)
        sr.uuid()
        sr.uuid()
        sr.u32()
        sr.u8()
        sr.uuid()
        sr.uuid()
        sr.uuid()
        sr.uuid()
        sr.uuid()
        sr.u32()
        sr.u32()
        sr.u32()
        sr.u32()
        sr.u32()
        sr.bool()
        assertEquals(Messages.NULL_UUID, sr.uuid())
        sr.u8()
        sr.u8()
        sr.u32()
        sr.u8()
        sr.s32()
        sr.str1()
        sr.str1()
        sr.s32()
        assertEquals(expectedCrc, sr.u32())
        assertEquals(0, sr.remaining)

        assertTrue("Caps.WANTED must request UpdateScriptAgent", "UpdateScriptAgent" in Caps.WANTED)
    }

    @Test
    fun objectPermissionsLogicEnforcesOwnerMaskCeilingAndCopyOrTransferRule() {
        val fullOwner = ObjectPermissionsLogic.PERM_ALL
        // Turning off Copy when Transfer is already off must automatically re-enable Transfer.
        val afterDisablingCopy = ObjectPermissionsLogic.sanitizeNextOwnerMask(
            ownerMask = fullOwner,
            desiredNextOwnerMask = ObjectPermissionsLogic.PERM_MODIFY,
            toggledBit = ObjectPermissionsLogic.PERM_COPY,
        )
        assertTrue((afterDisablingCopy and ObjectPermissionsLogic.PERM_TRANSFER) != 0L)
        assertEquals(0L, afterDisablingCopy and ObjectPermissionsLogic.PERM_COPY)
        assertTrue((afterDisablingCopy and ObjectPermissionsLogic.PERM_MODIFY) != 0L)

        // Turning off Transfer when Copy is already off must automatically re-enable Copy.
        val afterDisablingTransfer = ObjectPermissionsLogic.sanitizeNextOwnerMask(
            ownerMask = fullOwner,
            desiredNextOwnerMask = 0L,
            toggledBit = ObjectPermissionsLogic.PERM_TRANSFER,
        )
        assertTrue((afterDisablingTransfer and ObjectPermissionsLogic.PERM_COPY) != 0L)
        assertEquals(0L, afterDisablingTransfer and ObjectPermissionsLogic.PERM_TRANSFER)

        // Next Owner cannot grant Modify or Transfer if ownerMask only has Copy.
        val copyOnlyOwner = ObjectPermissionsLogic.PERM_COPY or ObjectPermissionsLogic.PERM_MOVE
        val clamped = ObjectPermissionsLogic.sanitizeNextOwnerMask(
            ownerMask = copyOnlyOwner,
            desiredNextOwnerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_TRANSFER,
            toggledBit = ObjectPermissionsLogic.PERM_COPY,
        )
        assertEquals(0L, clamped and ObjectPermissionsLogic.PERM_MODIFY)
        assertEquals(0L, clamped and ObjectPermissionsLogic.PERM_TRANSFER)
        assertTrue((clamped and ObjectPermissionsLogic.PERM_COPY) != 0L)
    }

    @Test
    fun copyInventoryToTaskRemovesNoCopyItemFromLocalInventoryAndDefersRefresh() = runBlocking {
        val sim = FakeSim()
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val noCopyItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = objectsId,
            name = "Rare Trophy",
            assetType = 6,
            invType = 6,
            description = "One of a kind",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryItem.PERM_TRANSFER or InventoryItem.PERM_MODIFY,
        )
        val copyableItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = objectsId,
            name = "Backup Script",
            assetType = 10,
            invType = 10,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
        )
        assertFalse(noCopyItem.canOwnerCopy)
        assertTrue(copyableItem.canOwnerCopy)

        val http = object : Http {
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
            ) = HttpResponse(200, app.linkpoint.core.llsd.Llsd.toXml(emptyMap<String, Any>()).toByteArray())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = "",
                circuitCode = 91,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://fake.local/seed",
                firstName = "Task",
                lastName = "Mover",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = listOf(
                    app.linkpoint.core.model.InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                    app.linkpoint.core.model.InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                ),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            val _ = session.region.awaitState(what = "region") { it != null }
            assertNotNull(session.region.value)

            // Seed local inventory via BulkUpdateInventory
            val seedBody = WireWriter()
                .uuid(sim.agent)
                .uuid(UUID.randomUUID())
                .u8(0) // FolderData count
                .u8(2) // ItemData count
                .apply {
                    for (it in listOf(noCopyItem, copyableItem)) {
                        uuid(it.id)
                        u32(0L)
                        uuid(it.parentId)
                        uuid(sim.agent)
                        uuid(sim.agent)
                        uuid(Messages.NULL_UUID)
                        u32(it.baseMask)
                        u32(it.ownerMask)
                        u32(it.groupMask)
                        u32(it.everyoneMask)
                        u32(it.nextOwnerMask)
                        bool(false)
                        uuid(it.assetId!!)
                        u8(it.assetType)
                        u8(it.invType)
                        u32(0L)
                        u8(0)
                        s32(0)
                        str1(it.name)
                        str1(it.description)
                        s32(0)
                        u32(0L)
                    }
                }
                .toByteArray()
            sim.inject(Outgoing(Msg.BulkUpdateInventory, seedBody, true))
            val _ = session.inventory.awaitState(what = "seeded inventory items") {
                it.items[objectsId].orEmpty().size >= 2
            }
            assertEquals(2, session.inventory.value.items[objectsId].orEmpty().size)

            sim.packets.clear()
            session.copyInventoryToTask(localId = 777L, item = noCopyItem)

            // No-copy item must be removed from local inventory immediately
            assertFalse(
                "Moved no-copy item must be removed from local inventory",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == noCopyItem.id },
            )
            assertTrue(
                "Other items in the same folder must remain intact",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == copyableItem.id },
            )

            // UpdateTaskInventory is sent first, followed by deferred RequestTaskInventory
            val _ = sim.awaitPacket(Msg.RequestTaskInventory)
            val updateIdx = sim.packets.indexOfFirst { it.first == Msg.UpdateTaskInventory }
            val refreshIdx = sim.packets.indexOfFirst { it.first == Msg.RequestTaskInventory }
            assertTrue("UpdateTaskInventory must be sent", updateIdx >= 0)
            assertTrue("Deferred RequestTaskInventory must be sent after UpdateTaskInventory", refreshIdx > updateIdx)

            // Copyable item remains in local inventory
            session.copyInventoryToTask(localId = 777L, item = copyableItem)
            assertTrue(
                "Copyable item must stay in local inventory",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == copyableItem.id },
            )
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun taskInventoryParserExtractsOwnerIdAndComputesCanModify() {
        val modScriptId = UUID.randomUUID()
        val noModScriptId = UUID.randomUUID()
        val ownerUuid = UUID.fromString("aaaaaaaa-1111-4222-8333-444444444444")
        val raw = """
            inv_object	0
            {
            	obj_id	00000000-0000-0000-0000-000000000001
            }
            inv_item	0
            {
            	item_id	$modScriptId
            	parent_id	00000000-0000-0000-0000-000000000001
            	permissions 0
            	{
            		base_mask	0008c000
            		owner_mask	0008c000
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	00008000
            		owner_id	$ownerUuid
            	}
            	asset_id	00000000-0000-0000-0000-000000000000
            	type	lsltext
            	inv_type	lsl
            	name	ModNoTransScript|
            	desc	|
            }
            inv_item	0
            {
            	item_id	$noModScriptId
            	parent_id	00000000-0000-0000-0000-000000000001
            	permissions 0
            	{
            		base_mask	00088000
            		owner_mask	00088000
            		next_owner_mask	00008000
            		owner_id	$ownerUuid
            	}
            	asset_id	00000000-0000-0000-0000-000000000000
            	type	lsltext
            	inv_type	lsl
            	name	NoModScript|
            	desc	|
            }
        """.trimIndent()

        val byId = TaskInventoryParser.parse(raw).associateBy { it.itemId }
        val modItem = byId.getValue(modScriptId)
        val noModItem = byId.getValue(noModScriptId)

        assertEquals(null, modItem.assetId)
        assertTrue("Modifiable non-full-perm script must report canModify = true", modItem.canModify)
        assertEquals(ownerUuid, modItem.ownerId)

        assertEquals(null, noModItem.assetId)
        assertFalse("No-modify script must report canModify = false", noModItem.canModify)
        assertEquals(ownerUuid, noModItem.ownerId)
    }

    @Test
    fun transferSimInvItemRequestEncodesExact100ByteInvItemParams() {
        val transferId = UUID.randomUUID()
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val taskId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val assetId = UUID(0L, 0L)

        val out = Messages.transferSimInvItemRequest(
            transferId = transferId,
            agentId = agentId,
            sessionId = sessionId,
            ownerId = ownerId,
            taskId = taskId,
            itemId = itemId,
            assetId = assetId,
            assetType = 10,
        )
        assertEquals(Msg.TransferRequest, out.id)
        assertTrue(out.reliable)
        assertTrue(out.zeroCoded)

        val r = WireReader(out.body)
        assertEquals(transferId, r.uuid())
        assertEquals(Messages.TRANSFER_CHANNEL_ASSET, r.s32())
        assertEquals(Messages.TRANSFER_SOURCE_SIM_INV_ITEM, r.s32())
        assertEquals(100.0f, r.f32(), 1e-3f)
        val params = r.bin2()
        assertEquals(0, r.remaining)
        assertEquals(100, params.size)

        val pr = WireReader(params)
        assertEquals(agentId, pr.uuid())
        assertEquals(sessionId, pr.uuid())
        assertEquals(ownerId, pr.uuid())
        assertEquals(taskId, pr.uuid())
        assertEquals(itemId, pr.uuid())
        assertEquals(assetId, pr.uuid())
        assertEquals(10, pr.s32())
        assertEquals(0, pr.remaining)
    }

    @Test
    fun fetchTaskAssetTextTransfersMaskedScriptViaSimInvItem() = runBlocking {
        val taskId = UUID.fromString("11111111-aaaa-4bbb-8ccc-111111111111")
        val itemId = UUID.fromString("22222222-aaaa-4bbb-8ccc-222222222222")
        val ownerId = UUID.fromString("33333333-aaaa-4bbb-8ccc-333333333333")
        val expectedSource = "// Real in-world script\ndefault\n{\n    touch_start(integer n)\n    {\n        llSay(0, \"Verified!\");\n    }\n}\n"
        val sourceBytes = expectedSource.toByteArray(Charsets.UTF_8)
        val splitAt = sourceBytes.size / 2
        val capturedSourceType = CopyOnWriteArrayList<Int>()
        val capturedTaskAndItem = CopyOnWriteArrayList<Triple<UUID, UUID, UUID>>()

        TaskInvSim(
            taskId = taskId,
            onTransferRequest = { sim, transferId, channelType, sourceType, params ->
                capturedSourceType += sourceType
                val pr = WireReader(params)
                val _ = pr.uuid() // agentId
                val _ = pr.uuid() // sessionId
                val reqOwner = pr.uuid()
                val reqTask = pr.uuid()
                val reqItem = pr.uuid()
                val reqAsset = pr.uuid()
                val reqType = pr.s32()
                assertEquals(UUID(0L, 0L), reqAsset)
                assertEquals(10, reqType)
                capturedTaskAndItem += Triple(reqOwner, reqTask, reqItem)

                sim.send(
                    Messages.transferInfo(
                        transferId = transferId,
                        channelType = channelType,
                        status = Messages.TRANSFER_STATUS_OK,
                        size = sourceBytes.size,
                    ),
                    zero = true,
                )
                sim.send(
                    Messages.transferPacket(
                        transferId = transferId,
                        channelType = channelType,
                        packet = 0,
                        status = Messages.TRANSFER_STATUS_OK,
                        data = sourceBytes.copyOfRange(0, splitAt),
                    ),
                )
                sim.send(
                    Messages.transferPacket(
                        transferId = transferId,
                        channelType = channelType,
                        packet = 1,
                        status = Messages.TRANSFER_STATUS_DONE,
                        data = sourceBytes.copyOfRange(splitAt, sourceBytes.size),
                    ),
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                val fetched = session.fetchTaskAssetText(
                    taskId = taskId,
                    itemId = itemId,
                    assetType = 10,
                    ownerId = ownerId,
                    assetId = null,
                )
                assertEquals(expectedSource, fetched)
                assertEquals(listOf(Messages.TRANSFER_SOURCE_SIM_INV_ITEM), capturedSourceType)
                assertEquals(listOf(Triple(ownerId, taskId, itemId)), capturedTaskAndItem)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun fetchTaskAssetTextThrowsOnInsufficientPermissionsAndUnknownSource() = runBlocking {
        val taskId = UUID.fromString("44444444-aaaa-4bbb-8ccc-444444444444")
        val deniedItemId = UUID.fromString("55555555-aaaa-4bbb-8ccc-555555555555")
        val missingItemId = UUID.fromString("66666666-aaaa-4bbb-8ccc-666666666666")

        TaskInvSim(
            taskId = taskId,
            onTransferRequest = { sim, transferId, channelType, _, params ->
                val pr = WireReader(params)
                val _ = pr.uuid() // agentId
                val _ = pr.uuid() // sessionId
                val _ = pr.uuid() // ownerId
                val _ = pr.uuid() // taskId
                val reqItem = pr.uuid()
                val status = if (reqItem == deniedItemId) {
                    Messages.TRANSFER_STATUS_INSUFFICIENT_PERMISSIONS
                } else {
                    Messages.TRANSFER_STATUS_UNKNOWN_SOURCE
                }
                sim.send(
                    Messages.transferInfo(
                        transferId = transferId,
                        channelType = channelType,
                        status = status,
                        size = 0,
                    ),
                    zero = true,
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                val permErr = assertThrows(java.io.IOException::class.java) {
                    runBlocking {
                        session.fetchTaskAssetText(taskId = taskId, itemId = deniedItemId, assetType = 10)
                    }
                }
                assertTrue(
                    "Permission error should mention permissions: ${permErr.message}",
                    permErr.message.orEmpty().contains("permission", ignoreCase = true),
                )

                val missingErr = assertThrows(java.io.IOException::class.java) {
                    runBlocking {
                        session.fetchTaskAssetText(taskId = taskId, itemId = missingItemId, assetType = 10)
                    }
                }
                assertTrue(
                    "Missing asset error should explain failure: ${missingErr.message}",
                    missingErr.message.orEmpty().contains("not found", ignoreCase = true),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    private fun sampleNotecardAssetBytes(
        embeddedItemId: UUID,
        embeddedName: String,
        bodyText: String,
    ): ByteArray {
        val bodyBytes = bodyText.toByteArray(Charsets.UTF_8)
        val raw = buildString {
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
            append("\t\tname\t$embeddedName|\n")
            append("\t\tdesc\tMain entrance|\n")
            append("\t}\n")
            append("}\n")
            append("}\n")
            append("Text length ${bodyBytes.size}\n")
            append(bodyText)
            append("}\n")
        }
        return raw.toByteArray(Charsets.UTF_8)
    }

    @Test
    fun fetchTaskNotecardTransfersMaskedNotecardViaSimInvItemAndParsesEmbeddedItems() = runBlocking {
        val taskId = UUID.fromString("11111111-bbbb-4ccc-8ddd-111111111111")
        val itemId = UUID.fromString("22222222-bbbb-4ccc-8ddd-222222222222")
        val ownerId = UUID.fromString("33333333-bbbb-4ccc-8ddd-333333333333")
        val embeddedItemId = UUID.fromString("44444444-bbbb-4ccc-8ddd-444444444444")
        val expectedBody = "Visit \uDBC0\uDC00 or secondlife://Autumn%20Plaza/128/64/25"
        val payloadBytes = sampleNotecardAssetBytes(
            embeddedItemId = embeddedItemId,
            embeddedName = "Autumn Plaza Landmark",
            bodyText = expectedBody,
        )
        val splitAt = payloadBytes.size / 2
        val capturedRequests = CopyOnWriteArrayList<Triple<Int, UUID, Int>>()

        TaskInvSim(
            taskId = taskId,
            onTransferRequest = { sim, transferId, channelType, sourceType, params ->
                val pr = WireReader(params)
                val _ = pr.uuid() // agentId
                val _ = pr.uuid() // sessionId
                val reqOwner = pr.uuid()
                val reqTask = pr.uuid()
                val reqItem = pr.uuid()
                val reqAsset = pr.uuid()
                val reqType = pr.s32()
                assertEquals(ownerId, reqOwner)
                assertEquals(taskId, reqTask)
                assertEquals(itemId, reqItem)
                assertEquals(Messages.NULL_UUID, reqAsset)
                capturedRequests += Triple(sourceType, reqAsset, reqType)

                sim.send(
                    Messages.transferInfo(
                        transferId = transferId,
                        channelType = channelType,
                        status = Messages.TRANSFER_STATUS_OK,
                        size = payloadBytes.size,
                    ),
                    zero = true,
                )
                sim.send(
                    Messages.transferPacket(
                        transferId = transferId,
                        channelType = channelType,
                        packet = 0,
                        status = Messages.TRANSFER_STATUS_OK,
                        data = payloadBytes.copyOfRange(0, splitAt),
                    ),
                )
                sim.send(
                    Messages.transferPacket(
                        transferId = transferId,
                        channelType = channelType,
                        packet = 1,
                        status = Messages.TRANSFER_STATUS_DONE,
                        data = payloadBytes.copyOfRange(splitAt, payloadBytes.size),
                    ),
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                val parsedFromNull = session.fetchTaskNotecard(
                    taskId = taskId,
                    itemId = itemId,
                    ownerId = ownerId,
                    assetId = null,
                )
                assertEquals(expectedBody, parsedFromNull.bodyText)
                assertEquals(1, parsedFromNull.embeddedItemCount)
                assertEquals(1, parsedFromNull.embeddedItems.size)
                assertEquals(embeddedItemId, parsedFromNull.embeddedItems[0].itemId)
                assertEquals("Autumn Plaza Landmark", parsedFromNull.embeddedItems[0].name)
                assertEquals(3, parsedFromNull.embeddedItems[0].assetType)

                val parsedFromNullUuid = session.fetchTaskNotecard(
                    taskId = taskId,
                    itemId = itemId,
                    ownerId = ownerId,
                    assetId = Messages.NULL_UUID,
                )
                assertEquals(expectedBody, parsedFromNullUuid.bodyText)
                assertEquals(2, capturedRequests.size)
                for ((sourceType, reqAsset, reqType) in capturedRequests) {
                    assertEquals(Messages.TRANSFER_SOURCE_SIM_INV_ITEM, sourceType)
                    assertEquals(Messages.NULL_UUID, reqAsset)
                    assertEquals(7, reqType)
                }
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun fetchTaskNotecardFetchesUnmaskedNotecardViaViewerAssetCapability() = runBlocking {
        val taskId = UUID.fromString("55555555-bbbb-4ccc-8ddd-555555555555")
        val itemId = UUID.fromString("66666666-bbbb-4ccc-8ddd-666666666666")
        val assetId = UUID.fromString("77777777-bbbb-4ccc-8ddd-777777777777")
        val embeddedItemId = UUID.fromString("88888888-bbbb-4ccc-8ddd-888888888888")
        val expectedBody = "Unmasked card with \uDBC0\uDC00"
        val payloadBytes = sampleNotecardAssetBytes(
            embeddedItemId = embeddedItemId,
            embeddedName = "Store Landmark",
            bodyText = expectedBody,
        )
        val requestedUrls = CopyOnWriteArrayList<String>()
        val udpTransfers = CopyOnWriteArrayList<UUID>()
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                requestedUrls += url
                return if (url == "http://127.0.0.1/viewer-asset?notecard_id=$assetId") {
                    HttpResponse(200, payloadBytes)
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                requestedUrls += url
                return if (url == "http://127.0.0.1/seed") {
                    val xml = Llsd.toXml(mapOf("ViewerAsset" to "http://127.0.0.1/viewer-asset"))
                    HttpResponse(200, xml.toByteArray(Charsets.UTF_8))
                } else {
                    HttpResponse(404, ByteArray(0))
                }
            }
        }

        TaskInvSim(
            taskId = taskId,
            onTransferRequest = { _, transferId, _, _, _ ->
                udpTransfers += transferId
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(fakeHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login(seedCapability = "http://127.0.0.1/seed"))
                val _ = session.capabilities.awaitState(what = "ViewerAsset capability") { it["ViewerAsset"] != null }
                val parsed = session.fetchTaskNotecard(
                    taskId = taskId,
                    itemId = itemId,
                    assetId = assetId,
                )
                assertEquals(expectedBody, parsed.bodyText)
                assertEquals(1, parsed.embeddedItems.size)
                assertEquals(embeddedItemId, parsed.embeddedItems[0].itemId)
                assertEquals("Store Landmark", parsed.embeddedItems[0].name)
                assertTrue(
                    "Expected ViewerAsset request for notecard_id=$assetId",
                    requestedUrls.contains("http://127.0.0.1/viewer-asset?notecard_id=$assetId"),
                )
                assertTrue("Unmasked notecard should not trigger UDP transfer", udpTransfers.isEmpty())
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }

    @Test
    fun fetchTaskNotecardThrowsNotecardAwareErrorsOnPermissionDeniedAndUnknownSource() = runBlocking {
        val taskId = UUID.fromString("99999999-bbbb-4ccc-8ddd-999999999999")
        val deniedItemId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-aaaaaaaaaaaa")
        val missingItemId = UUID.fromString("bbbbbbbb-bbbb-4ccc-8ddd-bbbbbbbbbbbb")

        TaskInvSim(
            taskId = taskId,
            onTransferRequest = { sim, transferId, channelType, _, params ->
                val pr = WireReader(params)
                val _ = pr.uuid() // agentId
                val _ = pr.uuid() // sessionId
                val _ = pr.uuid() // ownerId
                val _ = pr.uuid() // taskId
                val reqItem = pr.uuid()
                val status = if (reqItem == deniedItemId) {
                    Messages.TRANSFER_STATUS_INSUFFICIENT_PERMISSIONS
                } else {
                    Messages.TRANSFER_STATUS_UNKNOWN_SOURCE
                }
                sim.send(
                    Messages.transferInfo(
                        transferId = transferId,
                        channelType = channelType,
                        status = status,
                        size = 0,
                    ),
                    zero = true,
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(noHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login())
                val permErr = assertThrows(java.io.IOException::class.java) {
                    runBlocking {
                        session.fetchTaskNotecard(taskId = taskId, itemId = deniedItemId, assetId = null)
                    }
                }
                assertTrue(
                    "Permission error should mention notecard: ${permErr.message}",
                    permErr.message.orEmpty().contains("notecard", ignoreCase = true),
                )
                assertTrue(
                    "Permission error should mention permissions: ${permErr.message}",
                    permErr.message.orEmpty().contains("permission", ignoreCase = true),
                )

                val missingErr = assertThrows(java.io.IOException::class.java) {
                    runBlocking {
                        session.fetchTaskNotecard(taskId = taskId, itemId = missingItemId, assetId = null)
                    }
                }
                assertTrue(
                    "Missing notecard error should mention notecard: ${missingErr.message}",
                    missingErr.message.orEmpty().contains("notecard", ignoreCase = true),
                )
                assertTrue(
                    "Missing notecard error should mention not found: ${missingErr.message}",
                    missingErr.message.orEmpty().contains("not found", ignoreCase = true),
                )
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
