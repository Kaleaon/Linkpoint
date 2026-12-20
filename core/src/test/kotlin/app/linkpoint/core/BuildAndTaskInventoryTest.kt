package app.linkpoint.core

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.ObjectPermissionsLogic
import app.linkpoint.core.model.TaskInventoryLoadState
import app.linkpoint.core.model.TaskInventoryParser
import app.linkpoint.core.model.WearableType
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
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun textureEntrySerializeRoundTripsMaterialMediaTexGenAndReservedFlags() {
        val texDefault = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val defFace = FaceAppearance(
            textureId = texDefault,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0.1f,
            fullbright = false,
            bumpiness = 5, // Bricks
            shininess = 2, // Medium
            texGen = FaceAppearance.TEX_GEN_PLANAR,
            hasMedia = false,
            mediaReservedFlags = 0xA8,
        )
        // Face 1 overrides material bits only
        val face1 = defFace.copy(
            fullbright = true,
            bumpiness = 17, // Weave
            shininess = 3, // High
        )
        // Face 3 overrides media/texGen/reserved bits only (ensures media keys enter explicitFaces)
        val face3 = defFace.copy(
            texGen = FaceAppearance.TEX_GEN_DEFAULT,
            hasMedia = true,
            mediaReservedFlags = 0x50,
        )
        // Face 5 shares the exact same media byte as Face 3 (tests bitfield bucket packing)
        val face5 = defFace.copy(
            texGen = FaceAppearance.TEX_GEN_DEFAULT,
            hasMedia = true,
            mediaReservedFlags = 0x50,
        )

        val te = TextureEntry(defFace, mapOf(1 to face1, 3 to face3, 5 to face5))
        val encoded = te.serialize()
        val parsed = TextureEntry.parse(encoded)
        assertNotNull(parsed)
        parsed!!

        // Verify bit-level wire encoding matches Official SL lltextureentry.h
        assertEquals((5 and 0x1F) or (2 shl 6), parsed.default.materialByte)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR or 0xA8, parsed.default.mediaFlagsByte)
        assertEquals(5, parsed.default.bumpiness)
        assertEquals(2, parsed.default.shininess)
        assertFalse(parsed.default.fullbright)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, parsed.default.texGen)
        assertFalse(parsed.default.hasMedia)
        assertEquals(0xA8, parsed.default.mediaReservedFlags)

        assertTrue(parsed.explicitFaces.containsAll(setOf(1, 3, 5)))

        val parsedFace1 = parsed.face(1)
        assertTrue(parsedFace1.fullbright)
        assertEquals(17, parsedFace1.bumpiness)
        assertEquals(3, parsedFace1.shininess)
        assertEquals(FaceAppearance.TEX_GEN_PLANAR, parsedFace1.texGen)
        assertFalse(parsedFace1.hasMedia)
        assertEquals(0xA8, parsedFace1.mediaReservedFlags)

        for (mediaFaceIdx in listOf(3, 5)) {
            val parsedMediaFace = parsed.face(mediaFaceIdx)
            assertEquals(5, parsedMediaFace.bumpiness)
            assertEquals(2, parsedMediaFace.shininess)
            assertFalse(parsedMediaFace.fullbright)
            assertEquals(FaceAppearance.TEX_GEN_DEFAULT, parsedMediaFace.texGen)
            assertTrue(parsedMediaFace.hasMedia)
            assertEquals(0x50, parsedMediaFace.mediaReservedFlags)
        }

        // FaceAppearance equals/hashCode must distinguish surface and media flags
        assertFalse(parsed.default == parsedFace1)
        assertFalse(parsed.default == parsed.face(3))
        assertEquals(parsed.face(3), parsed.face(5))
        assertEquals(parsed.face(3).hashCode(), parsed.face(5).hashCode())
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
            TaskInventoryTypeCase("callcard", "callcard", 2, 2, "Calling Card"),
            TaskInventoryTypeCase("landmark", "landmark", 3, 3, "Landmark"),
            TaskInventoryTypeCase("lndmrk", "lndmrk", 3, 3, "Landmark"),
            TaskInventoryTypeCase("LNDMRK", "LnDmRk", 3, 3, "Landmark"),
            TaskInventoryTypeCase("3", "3", 3, 3, "Landmark"),
            TaskInventoryTypeCase("script", "script", 4, 10, "Legacy Script"),
            TaskInventoryTypeCase("ScRiPt", "script", 4, 10, "Legacy Script"),
            TaskInventoryTypeCase("clothing", "clothing", 5, 18, "Clothing"),
            TaskInventoryTypeCase("object", "object", 6, 6, "Object"),
            TaskInventoryTypeCase("notecard", "notecard", 7, 7, "Notecard"),
            TaskInventoryTypeCase("category", "category", 8, 8, "Folder"),
            TaskInventoryTypeCase("CaTeGoRy", "category", 8, 8, "Folder"),
            TaskInventoryTypeCase("lsltext", "lsl", 10, 10, "LSL Script"),
            TaskInventoryTypeCase("lslbyte", "lsl", 11, 10, "LSL Bytecode"),
            TaskInventoryTypeCase("txtr_tga", "texture", 12, 0, "Texture (TGA)"),
            TaskInventoryTypeCase("TxTr_TgA", "texture", 12, 0, "Texture (TGA)"),
            TaskInventoryTypeCase("bodypart", "bodypart", 13, 18, "Body Part"),
            TaskInventoryTypeCase("snapshot", "snapshot", 15, 15, "Snapshot"),
            TaskInventoryTypeCase("SnApShOt", "snapshot", 15, 15, "Snapshot"),
            TaskInventoryTypeCase("snd_wav", "sound", 17, 1, "Sound (WAV)"),
            TaskInventoryTypeCase("SND_WAV", "sound", 17, 1, "Sound (WAV)"),
            TaskInventoryTypeCase("img_tga", "texture", 18, 0, "Image (TGA)"),
            TaskInventoryTypeCase("ImG_tGa", "texture", 18, 0, "Image (TGA)"),
            TaskInventoryTypeCase("jpeg", "snapshot", 19, 15, "Image (JPEG)"),
            TaskInventoryTypeCase("JpEg", "snapshot", 19, 15, "Image (JPEG)"),
            TaskInventoryTypeCase("animation", "animation", 20, 19, "Animation"),
            TaskInventoryTypeCase("animatn", "animatn", 20, 19, "Animation"),
            TaskInventoryTypeCase("AnImAtN", "ANIMATN", 20, 19, "Animation"),
            TaskInventoryTypeCase("20", "19", 20, 19, "Animation"),
            TaskInventoryTypeCase("gesture", "gesture", 21, 20, "Gesture"),
            TaskInventoryTypeCase("simstate", "object", 22, 6, "Simstate"),
            TaskInventoryTypeCase("SiMsTaTe", "object", 22, 6, "Simstate"),
            TaskInventoryTypeCase("link", "object", 24, 6, "Link"),
            TaskInventoryTypeCase("LiNk", "object", 24, 6, "Link"),
            TaskInventoryTypeCase("link_f", "category", 25, 8, "Folder Link"),
            TaskInventoryTypeCase("LiNk_F", "category", 25, 8, "Folder Link"),
            TaskInventoryTypeCase("mesh", "mesh", 49, 22, "Mesh"),
            TaskInventoryTypeCase("settings", "settings", 56, 25, "Settings"),
            TaskInventoryTypeCase("material", "material", 57, 26, "Material"),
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
            assertEquals(
                "Only lsltext (10) should be treated as editable script for '${testCase.assetTypeToken}'",
                testCase.expectedAssetType == 10,
                parsed.isScript,
            )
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
    fun objectPermissionsLogicCanModifyObjectEvaluatesOwnerGroupEveryoneAndUnloadedCases() {
        val agent = UUID.randomUUID()
        val other = UUID.randomUUID()
        val group = UUID.randomUUID()
        val otherGroup = UUID.randomUUID()
        val objId = UUID.randomUUID()

        // Unloaded / absent properties stay permissive so newly selected prims remain usable.
        assertTrue(ObjectPermissionsLogic.canModifyObject(null, agent, group))
        assertTrue(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(objectId = objId, ownerId = other),
                agent,
                group,
            ),
        )

        // Owner with PERM_MODIFY -> allowed; owner without PERM_MODIFY -> denied.
        assertTrue(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = agent,
                    ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                group,
            ),
        )
        assertFalse(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = agent,
                    ownerMask = ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                group,
            ),
        )

        // Active group matching groupId with group PERM_MODIFY -> allowed; missing bit or wrong group -> denied.
        assertTrue(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupId = group,
                    groupMask = ObjectPermissionsLogic.PERM_MODIFY,
                ),
                agent,
                group,
            ),
        )
        assertFalse(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupId = group,
                    groupMask = ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                group,
            ),
        )
        assertFalse(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    groupId = group,
                    groupMask = ObjectPermissionsLogic.PERM_MODIFY,
                ),
                agent,
                otherGroup,
            ),
        )

        // Everyone PERM_MODIFY -> allowed even for non-owner with no active group.
        assertTrue(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    everyoneMask = ObjectPermissionsLogic.PERM_MODIFY,
                ),
                agent,
                null,
            ),
        )
        assertFalse(
            ObjectPermissionsLogic.canModifyObject(
                app.linkpoint.core.model.ObjectInspectInfo(
                    objectId = objId,
                    ownerId = other,
                    ownerMask = ObjectPermissionsLogic.PERM_ALL,
                    everyoneMask = ObjectPermissionsLogic.PERM_COPY,
                ),
                agent,
                null,
            ),
        )
    }

    @Test
    fun taskInventoryParserRetainsBaseGroupEveryoneMasksAndGroupId() {
        val taskId = UUID.randomUUID()
        val fullItemId = UUID.randomUUID()
        val defaultItemId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val raw = buildString {
            appendLine("inv_object\t0")
            appendLine("{")
            appendLine("\tobj_id\t$taskId")
            appendLine("}")
            appendLine("inv_item\t0")
            appendLine("{")
            appendLine("\titem_id\t$fullItemId")
            appendLine("\tparent_id\t$taskId")
            appendLine("\tpermissions 0")
            appendLine("\t{")
            appendLine("\t\tbase_mask\t7fffffff")
            appendLine("\t\towner_mask\t0000c000")
            appendLine("\t\tgroup_mask\t00004000")
            appendLine("\t\teveryone_mask\t00008000")
            appendLine("\t\tnext_owner_mask\t00002000")
            appendLine("\t\towner_id\t$ownerId")
            appendLine("\t\tgroup_id\t$groupId")
            appendLine("\t}")
            appendLine("\ttype\tlsltext")
            appendLine("\tinv_type\tlsl")
            appendLine("\tname\tGroup Script|")
            appendLine("}")
            appendLine("inv_item\t0")
            appendLine("{")
            appendLine("\titem_id\t$defaultItemId")
            appendLine("\tparent_id\t$taskId")
            appendLine("\tpermissions 0")
            appendLine("\t{")
            appendLine("\t\towner_mask\t00008000")
            appendLine("\t\tgroup_id\t00000000-0000-0000-0000-000000000000")
            appendLine("\t}")
            appendLine("\ttype\tlsltext")
            appendLine("\tinv_type\tlsl")
            appendLine("\tname\tMinimal Script|")
            appendLine("}")
        }

        val byId = TaskInventoryParser.parse(raw).associateBy { it.itemId }
        val fullItem = requireNotNull(byId[fullItemId])
        assertEquals(0x7fffffffL, fullItem.baseMask)
        assertEquals(0x0000c000L, fullItem.ownerMask)
        assertEquals(0x00004000L, fullItem.groupMask)
        assertEquals(0x00008000L, fullItem.everyoneMask)
        assertEquals(0x00002000L, fullItem.nextOwnerMask)
        assertEquals(ownerId, fullItem.ownerId)
        assertEquals(groupId, fullItem.groupId)

        val defaultItem = requireNotNull(byId[defaultItemId])
        assertEquals(0L, defaultItem.baseMask)
        assertEquals(0x00008000L, defaultItem.ownerMask)
        assertEquals(0L, defaultItem.groupMask)
        assertEquals(0L, defaultItem.everyoneMask)
        assertEquals(0L, defaultItem.nextOwnerMask)
        assertEquals(null, defaultItem.ownerId)
        assertEquals(null, defaultItem.groupId)
    }

    @Test
    fun objectPermissionsLogicEvaluatesTaskScriptControlAndTaskItemModify() {
        val agent = UUID.randomUUID()
        val other = UUID.randomUUID()
        val group = UUID.randomUUID()
        val otherGroup = UUID.randomUUID()
        val objId = UUID.randomUUID()

        fun script(
            ownerId: UUID? = agent,
            groupId: UUID? = null,
            ownerMask: Long = ObjectPermissionsLogic.PERM_ALL,
            groupMask: Long = 0L,
            everyoneMask: Long = 0L,
        ) = app.linkpoint.core.model.TaskInventoryItem(
            itemId = UUID.randomUUID(),
            parentId = objId,
            assetId = UUID.randomUUID(),
            name = "Test Script",
            description = "",
            assetType = 10,
            invType = 10,
            ownerMask = ownerMask,
            ownerId = ownerId,
            baseMask = ObjectPermissionsLogic.PERM_ALL,
            groupMask = groupMask,
            everyoneMask = everyoneMask,
            groupId = groupId,
        )

        // 1. Third-party non-modifiable prim denies both script control and script editing even if script ownerMask has PERM_MODIFY.
        val thirdPartyPrim = app.linkpoint.core.model.ObjectInspectInfo(
            objectId = objId,
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
        )
        val thirdPartyScript = script(ownerId = other, ownerMask = ObjectPermissionsLogic.PERM_ALL)
        assertFalse(ObjectPermissionsLogic.canControlTaskScripts(thirdPartyPrim, agent, group))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(thirdPartyPrim, thirdPartyScript, agent, group))

        // 2. Owned modifiable prim with a commercial no-modify script allows control but keeps source read-only.
        val ownedPrim = app.linkpoint.core.model.ObjectInspectInfo(
            objectId = objId,
            ownerId = agent,
            ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY,
        )
        val ownedNoModScript = script(ownerId = agent, ownerMask = ObjectPermissionsLogic.PERM_COPY)
        val ownedModScript = script(ownerId = agent, ownerMask = ObjectPermissionsLogic.PERM_MODIFY or ObjectPermissionsLogic.PERM_COPY)
        assertTrue(ObjectPermissionsLogic.canControlTaskScripts(ownedPrim, agent, group))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(ownedPrim, ownedNoModScript, agent, group))
        assertTrue(ObjectPermissionsLogic.canModifyTaskItem(ownedPrim, ownedModScript, agent, group))

        // 3. Group-shared modifiable prim and script require matching active group and PERM_MODIFY in groupMask.
        val groupPrim = app.linkpoint.core.model.ObjectInspectInfo(
            objectId = objId,
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupId = group,
            groupMask = ObjectPermissionsLogic.PERM_MODIFY,
        )
        val groupModScript = script(
            ownerId = other,
            groupId = group,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupMask = ObjectPermissionsLogic.PERM_MODIFY,
        )
        val groupNoModScript = script(
            ownerId = other,
            groupId = group,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            groupMask = ObjectPermissionsLogic.PERM_COPY,
        )
        assertTrue(ObjectPermissionsLogic.canControlTaskScripts(groupPrim, agent, group))
        assertTrue(ObjectPermissionsLogic.canModifyTaskItem(groupPrim, groupModScript, agent, group))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(groupPrim, groupNoModScript, agent, group))
        assertFalse(ObjectPermissionsLogic.canControlTaskScripts(groupPrim, agent, otherGroup))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(groupPrim, groupModScript, agent, otherGroup))

        // 4. Everyone-modifiable prim and script allow modify even without group membership.
        val everyonePrim = app.linkpoint.core.model.ObjectInspectInfo(
            objectId = objId,
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            everyoneMask = ObjectPermissionsLogic.PERM_MODIFY,
        )
        val everyoneModScript = script(
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            everyoneMask = ObjectPermissionsLogic.PERM_MODIFY,
        )
        val everyoneNoModScript = script(
            ownerId = other,
            ownerMask = ObjectPermissionsLogic.PERM_ALL,
            everyoneMask = ObjectPermissionsLogic.PERM_COPY,
        )
        assertTrue(ObjectPermissionsLogic.canControlTaskScripts(everyonePrim, agent, null))
        assertTrue(ObjectPermissionsLogic.canModifyTaskItem(everyonePrim, everyoneModScript, agent, null))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(everyonePrim, everyoneNoModScript, agent, null))

        // 5. Absent or zero-mask ObjectInspectInfo stays fail-open for script control while still respecting item masks.
        assertTrue(ObjectPermissionsLogic.canControlTaskScripts(null, agent, group))
        assertTrue(ObjectPermissionsLogic.canModifyTaskItem(null, ownedModScript, agent, group))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(null, ownedNoModScript, agent, group))
        assertFalse(ObjectPermissionsLogic.canModifyTaskItem(null, thirdPartyScript, agent, group))
    }

    @Test
    fun copyInventoryToTaskPreservesNoCopyItemUntilSimulatorFolderRefresh() = runBlocking {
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

        val fetchCapUrl = "http://fake.local/fetch-descendents"
        val refreshedFolders = java.util.concurrent.CopyOnWriteArrayList<UUID>()
        val serverItems = java.util.concurrent.atomic.AtomicReference<List<InventoryItem>>(
            listOf(noCopyItem, copyableItem),
        )
        val fetchGate = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>(null)
        val fetchDone = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>(null)

        fun llsdItem(it: InventoryItem): Map<String, Any> = mapOf(
            "item_id" to it.id,
            "parent_id" to it.parentId,
            "name" to it.name,
            "desc" to it.description,
            "type" to it.assetType,
            "inv_type" to it.invType,
            "asset_id" to (it.assetId ?: Messages.NULL_UUID),
            "permissions" to mapOf(
                "owner_id" to sim.agent,
                "creator_id" to sim.agent,
                "base_mask" to it.baseMask.toInt(),
                "owner_mask" to it.ownerMask.toInt(),
                "group_mask" to it.groupMask.toInt(),
                "everyone_mask" to it.everyoneMask.toInt(),
                "next_owner_mask" to it.nextOwnerMask.toInt(),
            ),
        )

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
            ): HttpResponse {
                if (url == "http://fake.local/seed") {
                    return HttpResponse(
                        200,
                        app.linkpoint.core.llsd.Llsd.toXml(
                            mapOf("FetchInventoryDescendents2" to fetchCapUrl),
                        ).toByteArray(),
                    )
                }
                if (url == fetchCapUrl) {
                    val req = app.linkpoint.core.llsd.Llsd.parseXml(body) as? Map<*, *>
                    val folders = (req?.get("folders") as? List<*>).orEmpty()
                    val reqFolderId = folders.firstOrNull()?.let { (it as? Map<*, *>)?.get("folder_id") as? UUID }
                    if (reqFolderId != null) {
                        refreshedFolders += reqFolderId
                    }
                    fetchGate.get()?.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    val currentItems = serverItems.get().map(::llsdItem)
                    val resp = mapOf(
                        "folders" to listOf(
                            mapOf(
                                "folder_id" to (reqFolderId ?: objectsId),
                                "owner_id" to sim.agent,
                                "version" to 2,
                                "descendents" to currentItems.size,
                                "categories" to emptyList<Any>(),
                                "items" to currentItems,
                            ),
                        ),
                    )
                    fetchDone.get()?.countDown()
                    return HttpResponse(200, app.linkpoint.core.llsd.Llsd.toXml(resp).toByteArray())
                }
                return HttpResponse(200, app.linkpoint.core.llsd.Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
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
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") {
                it["FetchInventoryDescendents2"] == fetchCapUrl
            }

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

            // 1. Rejected move: simulator still reports the no-copy item in source folder.
            sim.packets.clear()
            refreshedFolders.clear()
            val firstGate = java.util.concurrent.CountDownLatch(1)
            val firstDone = java.util.concurrent.CountDownLatch(1)
            fetchGate.set(firstGate)
            fetchDone.set(firstDone)

            session.copyInventoryToTask(localId = 777L, item = noCopyItem)

            // Local no-copy item must NOT be optimistically deleted before simulator confirmation.
            assertTrue(
                "No-copy item must remain in local inventory until simulator confirms move",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == noCopyItem.id },
            )
            assertTrue(
                "Other items in the same folder must remain intact",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == copyableItem.id },
            )

            // Release folder refresh; simulator still has noCopyItem (simulating rejection).
            firstGate.countDown()
            assertTrue("Source folder refresh must complete", firstDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val _ = session.inventory.awaitState(what = "reconciled folder loaded") { objectsId in it.loaded }
            assertTrue(
                "Rejected no-copy move must leave local item intact after simulator reconciliation",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == noCopyItem.id },
            )

            // UpdateTaskInventory is sent first, followed by deferred RequestTaskInventory + folder refresh.
            val _ = sim.awaitPacket(Msg.RequestTaskInventory)
            val updateIdx = sim.packets.indexOfFirst { it.first == Msg.UpdateTaskInventory }
            val refreshIdx = sim.packets.indexOfFirst { it.first == Msg.RequestTaskInventory }
            assertTrue("UpdateTaskInventory must be sent", updateIdx >= 0)
            assertTrue("Deferred RequestTaskInventory must be sent after UpdateTaskInventory", refreshIdx > updateIdx)
            assertTrue("Source folder must be force-refreshed", objectsId in refreshedFolders)

            // 2. Confirmed move: simulator omits noCopyItem on folder refresh.
            serverItems.set(listOf(copyableItem))
            val secondDone = java.util.concurrent.CountDownLatch(1)
            fetchGate.set(null)
            fetchDone.set(secondDone)
            session.copyInventoryToTask(localId = 777L, item = noCopyItem)
            assertTrue("Confirmed folder refresh must complete", secondDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val _ = session.inventory.awaitState(what = "confirmed no-copy removal") {
                it.items[objectsId].orEmpty().none { item -> item.id == noCopyItem.id }
            }
            assertFalse(
                "No-copy item must be removed once simulator confirms the move",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == noCopyItem.id },
            )
            assertTrue(
                "Copyable sibling must remain intact",
                session.inventory.value.items[objectsId].orEmpty().any { it.id == copyableItem.id },
            )

            // 3. Copyable item remains in local inventory without triggering deletion.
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
    fun taskInventoryMutationsRejectLibraryItemsAndKnownNoModifyPrims() = runBlocking {
        val sim = FakeSim()
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000099")
        val libOwnerId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val personalItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = objectsId,
            name = "Personal Box",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
        )
        val libraryItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libRootId,
            name = "Library Default Shirt",
            assetType = 5,
            invType = 5,
            description = "",
            assetId = UUID.randomUUID(),
            ownerId = libOwnerId,
            ownerMask = InventoryItem.PERM_COPY,
        )
        val noModLocalId = 888L
        val noModObjectId = UUID.randomUUID()
        val otherOwnerId = UUID.randomUUID()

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
                circuitCode = 92,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://fake.local/seed",
                firstName = "Guard",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = listOf(
                    app.linkpoint.core.model.InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                    app.linkpoint.core.model.InventoryFolder(objectsId, rootId, "Objects", 6, 1),
                ),
                libraryRootId = libRootId.toString(),
                libraryOwnerId = libOwnerId.toString(),
                librarySkeleton = listOf(
                    app.linkpoint.core.model.InventoryFolder(libRootId, UUID(0, 0), "Library", 8, 1),
                ),
                mfaHash = null,
                raw = emptyMap(),
            )
            session.connect(login)
            val _ = session.region.awaitState(what = "region") { it != null }

            // Register a known no-modify prim in scene and objectProperties.
            session.scene.putForTest(
                app.linkpoint.core.scene.SimObject(localId = noModLocalId, fullId = noModObjectId),
            )
            val propsBody = WireWriter()
                .u8(1)
                .uuid(noModObjectId)
                .uuid(otherOwnerId) // creator
                .uuid(otherOwnerId) // owner
                .uuid(Messages.NULL_UUID) // group
                .u64(0L) // creation date
                .u32(ObjectPermissionsLogic.PERM_COPY) // baseMask
                .u32(ObjectPermissionsLogic.PERM_COPY) // ownerMask
                .u32(0L) // groupMask
                .u32(0L) // everyoneMask
                .u32(0L) // nextOwnerMask
                .s32(0) // ownershipCost
                .u8(0) // saleType
                .s32(0) // salePrice
                .u8(0)
                .u8(0)
                .u8(0)
                .u32(0L) // category
                .s16(0) // inventorySerial
                .uuid(Messages.NULL_UUID)
                .uuid(Messages.NULL_UUID)
                .uuid(Messages.NULL_UUID)
                .uuid(Messages.NULL_UUID) // lastOwnerId
                .str1("Locked Prim")
                .str1("")
                .str1("")
                .str1("")
                .bin1(ByteArray(0))
                .toByteArray()
            sim.inject(Outgoing(Msg.ObjectProperties, propsBody, true))
            val _ = session.objectProperties.awaitState(what = "no-modify object properties") {
                it[noModObjectId]?.ownerMask == ObjectPermissionsLogic.PERM_COPY
            }

            sim.packets.clear()

            // 1. Library item must fail fast even on an unknown/modifiable prim.
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.copyInventoryToTask(localId = 123L, item = libraryItem)
            }
            assertTrue(
                "Library item rejection must not send UpdateTaskInventory",
                sim.packets.none { it.first == Msg.UpdateTaskInventory },
            )

            // 2. Known no-modify prim must reject copyInventoryToTask, createTaskScript, and removeTaskInventoryItem.
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.copyInventoryToTask(localId = noModLocalId, item = personalItem)
            }
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.createTaskScript(localId = noModLocalId)
            }
            val _ = assertThrows(IllegalArgumentException::class.java) {
                session.removeTaskInventoryItem(localId = noModLocalId, objectId = noModObjectId, itemId = UUID.randomUUID())
            }
            assertTrue(
                "No-modify prim rejections must not send mutation packets",
                sim.packets.none {
                    it.first == Msg.UpdateTaskInventory ||
                        it.first == Msg.RezScript ||
                        it.first == Msg.RemoveTaskInventory
                },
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

    @Test
    fun saveTaskScriptUpdatesBothTaskInventoriesAndTaskInventoryStatesWithNewAssetId() = runBlocking {
        val taskId = UUID.fromString("77777777-aaaa-4bbb-8ccc-777777777777")
        val scriptItemId = UUID.fromString("88888888-aaaa-4bbb-8ccc-888888888888")
        val oldAssetId = UUID.fromString("11111111-aaaa-4bbb-8ccc-111111111111")
        val newAssetId = UUID.fromString("99999999-aaaa-4bbb-8ccc-999999999999")
        val updateCap = "http://fake.local/cap/update-script-task"
        val uploaderUrl = "http://fake.local/upload/script-1"
        val taskInvPayload = """
            inv_object	0
            {
            	obj_id	$taskId
            }
            inv_item	0
            {
            	item_id	$scriptItemId
            	parent_id	$taskId
            	permissions 0
            	{
            		base_mask	0008e000
            		owner_mask	0008e000
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	00008000
            	}
            	asset_id	$oldAssetId
            	type	lsltext
            	inv_type	lsl
            	name	DoorScript|
            	desc	|
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val scriptHttp = object : Http {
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
            ): HttpResponse = when (url) {
                "http://127.0.0.1/seed" -> HttpResponse(
                    200,
                    app.linkpoint.core.llsd.Llsd.toXml(mapOf("UpdateScriptTask" to updateCap)).toByteArray(),
                )

                updateCap -> HttpResponse(
                    200,
                    app.linkpoint.core.llsd.Llsd.toXml(mapOf("uploader" to uploaderUrl, "state" to "upload")).toByteArray(),
                )

                uploaderUrl -> HttpResponse(
                    200,
                    app.linkpoint.core.llsd.Llsd.toXml(
                        mapOf(
                            "state" to "complete",
                            "compiled" to true,
                            "errors" to emptyList<String>(),
                            "new_asset" to newAssetId,
                        ),
                    ).toByteArray(),
                )

                else -> HttpResponse(404, ByteArray(0))
            }
        }

        TaskInvSim(
            taskId = taskId,
            onXferRequest = { sim, xferId ->
                sim.send(
                    Messages.sendXferPacket(
                        xferId = xferId,
                        packetNum = 0,
                        payload = taskInvPayload,
                        isLast = true,
                        totalSizePrefix = taskInvPayload.size,
                    ),
                )
            },
        ).use { sim ->
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = ViewerSession(scriptHttp, sc, endpointPolicy = EndpointPolicy.ALLOW_LOCAL)
            try {
                session.connect(sim.login().copy(seedCapability = "http://127.0.0.1/seed"))
                val _ = session.capabilities.awaitState(what = "UpdateScriptTask cap") {
                    it["UpdateScriptTask"] == updateCap
                }
                session.requestTaskInventory(localId = 101L)
                val _ = session.taskInventoryStates.awaitState(what = "initial task inventory loaded") {
                    val st = it[taskId]
                    st is TaskInventoryLoadState.Loaded && st.items.any { item -> item.itemId == scriptItemId }
                }

                val result = session.saveTaskScript(
                    taskId = taskId,
                    itemId = scriptItemId,
                    source = "default { state_entry() { llSay(0, \"Updated\"); } }",
                )
                assertTrue(result.compiled)
                assertEquals(newAssetId, result.newAssetId)

                val updatedMapItems = session.taskInventories.value[taskId]
                assertNotNull(updatedMapItems)
                assertEquals(newAssetId, updatedMapItems!!.single { it.itemId == scriptItemId }.assetId)

                val updatedLoadState = session.taskInventoryStates.value[taskId] as? TaskInventoryLoadState.Loaded
                assertNotNull("taskInventoryStates must be Loaded after saveTaskScript", updatedLoadState)
                assertEquals(
                    newAssetId,
                    updatedLoadState!!.items.single { it.itemId == scriptItemId }.assetId,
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

    private fun parseUpdateTaskInventoryCrc(body: ByteArray): Long {
        val r = WireReader(body)
        val _ = r.uuid() // AgentID
        val _ = r.uuid() // SessionID
        val _ = r.u32() // LocalID
        val _ = r.u8() // Key
        val _ = r.uuid() // ItemID
        val _ = r.uuid() // FolderID
        val _ = r.uuid() // CreatorID
        val _ = r.uuid() // OwnerID
        val _ = r.uuid() // GroupID
        val _ = r.u32() // BaseMask
        val _ = r.u32() // OwnerMask
        val _ = r.u32() // GroupMask
        val _ = r.u32() // EveryoneMask
        val _ = r.u32() // NextOwnerMask
        val _ = r.bool() // GroupOwned
        val _ = r.uuid() // TransactionID
        val _ = r.u8() // Type
        val _ = r.u8() // InvType
        val _ = r.u32() // Flags
        val _ = r.u8() // SaleType
        val _ = r.s32() // SalePrice
        val _ = r.str1() // Name
        val _ = r.str1() // Description
        val _ = r.s32() // CreationDate
        val crc = r.u32()
        assertEquals(0, r.remaining)
        return crc
    }

    @Test
    fun updateTaskInventoryRecomputesCrc32ForMovedCopiedAndAssetUpdatedItemsWithNonNullUuids() {
        val agentId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val sessionId = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa")
        val creatorId = UUID.fromString("22222222-3333-4444-8555-666666666666")
        val originalFolder = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val movedFolder = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val originalAsset = UUID.fromString("cccccccc-3333-4333-8333-333333333333")
        val updatedAsset = UUID.fromString("dddddddd-4444-4444-8444-444444444444")

        val baseItem = InventoryItem(
            id = UUID.fromString("eeeeeeee-5555-4555-8555-555555555555"),
            parentId = originalFolder,
            name = "Config Note",
            assetType = 7,
            invType = 7,
            description = "Settings",
            assetId = originalAsset,
            creatorId = creatorId,
            ownerId = agentId,
            creationDate = 1712345678,
        ).withRecomputedCrc32()
        val staleCrc = baseItem.crc32
        assertNotEquals(0L, staleCrc)

        // Simulate stale crc32 after move, copy, and asset save with non-null creatorId/ownerId.
        val movedStale = baseItem.copy(parentId = movedFolder)
        val copiedStale = baseItem.copy(id = UUID.fromString("ffffffff-6666-4666-8666-666666666666"), parentId = movedFolder)
        val assetSavedStale = baseItem.copy(assetId = updatedAsset)

        for (candidate in listOf(movedStale, copiedStale, assetSavedStale)) {
            assertEquals(staleCrc, candidate.crc32)
            assertNotEquals(staleCrc, candidate.computeCrc32())
            val out = Messages.updateTaskInventory(agentId, sessionId, localId = 777L, item = candidate)
            assertEquals(candidate.computeCrc32(), parseUpdateTaskInventoryCrc(out.body))
        }
    }

    @Test
    fun gestureNotecardScriptAndWearableSavesRefreshCachedCrc32() = runBlocking {
        FakeSim().use { sim ->
            val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            val gesturesId = UUID.fromString("00000000-0000-4000-8000-000000000015")
            val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000007")
            val scriptsId = UUID.fromString("00000000-0000-4000-8000-000000000010")
            val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000005")
            val secureId = UUID.fromString("99999999-8888-4777-8666-555555555555")

            val gestureItemId = UUID.fromString("11111111-aaaa-4aaa-8aaa-111111111111")
            val gestureOldAsset = UUID.fromString("11111111-bbbb-4bbb-8bbb-111111111111")
            val gestureNewAsset = UUID.fromString("11111111-cccc-4ccc-8ccc-111111111111")

            val notecardItemId = UUID.fromString("22222222-aaaa-4aaa-8aaa-222222222222")
            val notecardOldAsset = UUID.fromString("22222222-bbbb-4bbb-8bbb-222222222222")
            val notecardNewAsset = UUID.fromString("22222222-cccc-4ccc-8ccc-222222222222")

            val scriptItemId = UUID.fromString("33333333-aaaa-4aaa-8aaa-333333333333")
            val scriptOldAsset = UUID.fromString("33333333-bbbb-4bbb-8bbb-333333333333")
            val scriptNewAsset = UUID.fromString("33333333-cccc-4ccc-8ccc-333333333333")

            val wearableItemId = UUID.fromString("44444444-aaaa-4aaa-8aaa-444444444444")

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = when {
                    url.contains("notecard_id=$notecardOldAsset") -> HttpResponse(
                        200,
                        "Linden text version 2\n{\nLLEmbeddedItems version 1\n{\ncount 0\n}\nText length 3\nOld\n}\n".toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = when (url) {
                    "http://sim.test/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "FetchInventoryDescendents2" to "http://sim.test/fetch",
                                "UpdateGestureAgentInventory" to "http://sim.test/gesture-cap",
                                "UpdateNotecardAgentInventory" to "http://sim.test/notecard-cap",
                                "UpdateScriptAgent" to "http://sim.test/script-cap",
                                "ViewerAsset" to "http://sim.test/asset",
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/fetch" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to gesturesId,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to gestureItemId,
                                                "parent_id" to gesturesId,
                                                "name" to "Wave",
                                                "desc" to "",
                                                "type" to 21,
                                                "inv_type" to 20,
                                                "asset_id" to gestureOldAsset,
                                                "flags" to 0,
                                                "created_at" to 1712345601,
                                                "permissions" to mapOf(
                                                    "creator_id" to sim.agent,
                                                    "owner_id" to sim.agent,
                                                    "group_id" to Messages.NULL_UUID,
                                                    "is_owner_group" to false,
                                                    "base_mask" to 0x7FFFFFFF,
                                                    "owner_mask" to 0x7FFFFFFF,
                                                    "group_mask" to 0,
                                                    "everyone_mask" to 0,
                                                    "next_owner_mask" to 0x7FFFFFFF,
                                                ),
                                            ),
                                        ),
                                    ),
                                    mapOf(
                                        "folder_id" to notecardsId,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to notecardItemId,
                                                "parent_id" to notecardsId,
                                                "name" to "Notes",
                                                "desc" to "",
                                                "type" to 7,
                                                "inv_type" to 7,
                                                "asset_id" to notecardOldAsset,
                                                "flags" to 0,
                                                "created_at" to 1712345602,
                                                "permissions" to mapOf(
                                                    "creator_id" to sim.agent,
                                                    "owner_id" to sim.agent,
                                                    "group_id" to Messages.NULL_UUID,
                                                    "is_owner_group" to false,
                                                    "base_mask" to 0x7FFFFFFF,
                                                    "owner_mask" to 0x7FFFFFFF,
                                                    "group_mask" to 0,
                                                    "everyone_mask" to 0,
                                                    "next_owner_mask" to 0x7FFFFFFF,
                                                ),
                                            ),
                                        ),
                                    ),
                                    mapOf(
                                        "folder_id" to scriptsId,
                                        "categories" to emptyList<Any>(),
                                        "items" to listOf(
                                            mapOf(
                                                "item_id" to scriptItemId,
                                                "parent_id" to scriptsId,
                                                "name" to "HelloScript",
                                                "desc" to "",
                                                "type" to 10,
                                                "inv_type" to 10,
                                                "asset_id" to scriptOldAsset,
                                                "flags" to 0,
                                                "created_at" to 1712345603,
                                                "permissions" to mapOf(
                                                    "creator_id" to sim.agent,
                                                    "owner_id" to sim.agent,
                                                    "group_id" to Messages.NULL_UUID,
                                                    "is_owner_group" to false,
                                                    "base_mask" to 0x7FFFFFFF,
                                                    "owner_mask" to 0x7FFFFFFF,
                                                    "group_mask" to 0,
                                                    "everyone_mask" to 0,
                                                    "next_owner_mask" to 0x7FFFFFFF,
                                                ),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )

                    "http://sim.test/gesture-cap" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to "http://sim.test/gesture-upload")).toByteArray(),
                    )

                    "http://sim.test/gesture-upload" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "complete", "new_asset" to gestureNewAsset)).toByteArray(),
                    )

                    "http://sim.test/notecard-cap" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to "http://sim.test/notecard-upload")).toByteArray(),
                    )

                    "http://sim.test/notecard-upload" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "complete", "new_asset" to notecardNewAsset)).toByteArray(),
                    )

                    "http://sim.test/script-cap" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("uploader" to "http://sim.test/script-upload")).toByteArray(),
                    )

                    "http://sim.test/script-upload" -> HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "compiled" to true,
                                "new_asset" to scriptNewAsset,
                                "errors" to emptyList<Any>(),
                            ),
                        ).toByteArray(),
                    )

                    else -> HttpResponse(404, ByteArray(0))
                }
            }

            val login = LoginResult(
                agentId = sim.agent.toString(),
                sessionId = UUID.randomUUID().toString(),
                secureSessionId = secureId.toString(),
                circuitCode = 91,
                simIp = "127.0.0.1",
                simPort = sim.socket.localPort,
                seedCapability = "http://sim.test/seed",
                firstName = "Crc",
                lastName = "Tester",
                regionX = 256000,
                regionY = 256256,
                message = "",
                buddies = emptyList(),
                inventoryRootId = rootId.toString(),
                inventorySkeleton = listOf(
                    InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                    InventoryFolder(gesturesId, rootId, "Gestures", 21, 1),
                    InventoryFolder(notecardsId, rootId, "Notecards", 7, 1),
                    InventoryFolder(scriptsId, rootId, "Scripts", 10, 1),
                    InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                ),
                mfaHash = null,
                raw = emptyMap(),
            )

            val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val session = createTestViewerSession(http = http, scope = sc)
            try {
                session.connect(login)
                val _ = session.capabilities.awaitState(what = "save caps") {
                    "FetchInventoryDescendents2" in it &&
                        "UpdateGestureAgentInventory" in it &&
                        "UpdateNotecardAgentInventory" in it &&
                        "UpdateScriptAgent" in it
                }
                session.fetchInventoryFolder(gesturesId)
                session.fetchInventoryFolder(notecardsId)
                session.fetchInventoryFolder(scriptsId)

                // 1. Gesture save refreshes cached crc32.
                val beforeGesture = session.inventory.value.findItem(gestureItemId)!!
                val savedGestureAsset = session.saveGestureAsset(
                    beforeGesture,
                    GestureAsset(trigger = "/hi", steps = listOf(GestureStep.Chat("Hi!"))),
                )
                assertEquals(gestureNewAsset, savedGestureAsset)
                val afterGesture = session.inventory.value.findItem(gestureItemId)!!
                assertEquals(gestureNewAsset, afterGesture.assetId)
                assertEquals(afterGesture.computeCrc32(), afterGesture.crc32)
                assertNotEquals(beforeGesture.crc32, afterGesture.crc32)

                // 2. Notecard save refreshes cached crc32.
                val beforeNote = session.inventory.value.findItem(notecardItemId)!!
                val savedNoteAsset = session.saveNotecardText(beforeNote, "Updated note text")
                assertEquals(notecardNewAsset, savedNoteAsset)
                val afterNote = session.inventory.value.findItem(notecardItemId)!!
                assertEquals(notecardNewAsset, afterNote.assetId)
                assertEquals(afterNote.computeCrc32(), afterNote.crc32)
                assertNotEquals(beforeNote.crc32, afterNote.crc32)

                // 3. Inventory script save refreshes cached crc32.
                val beforeScript = session.inventory.value.findItem(scriptItemId)!!
                val compileRes = session.saveAgentScript(scriptItemId, "default { state_entry() {} }")
                assertTrue(compileRes.compiled)
                assertEquals(scriptNewAsset, compileRes.newAssetId)
                val afterScript = session.inventory.value.findItem(scriptItemId)!!
                assertEquals(scriptNewAsset, afterScript.assetId)
                assertEquals(afterScript.computeCrc32(), afterScript.crc32)
                assertNotEquals(beforeScript.crc32, afterScript.crc32)

                // 4. Wearable save (createWearableAsync -> persistWearableCopyViaUdp -> uploadWearableAsset) refreshes cached crc32.
                sim.packets.clear()
                val wearableResponder = sc.launch {
                    val createPkt = sim.awaitState(what = "CreateInventoryItem for wearable") { f ->
                        f.packets.firstOrNull { it.first == Msg.CreateInventoryItem }
                    }
                    val req = parseCreateInventoryItem(createPkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = req.transactionId,
                            callbackId = req.callbackId,
                            item = InventoryItem(
                                id = wearableItemId,
                                parentId = req.folderId,
                                name = req.name,
                                assetType = req.assetType,
                                invType = req.invType,
                                description = req.description,
                                assetId = null,
                                flags = req.wearableType,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                    val uploadPkt = sim.awaitState(what = "AssetUploadRequest for wearable") { f ->
                        f.packets.firstOrNull { it.first == Msg.AssetUploadRequest }
                    }
                    val rr = WireReader(uploadPkt.second)
                    val txId = rr.uuid()
                    val assetType = rr.u8()
                    val derivedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                    sim.inject(
                        Outgoing(
                            Msg.AssetUploadComplete,
                            WireWriter().uuid(derivedAsset).u8(assetType).bool(true).toByteArray(),
                            true,
                        ),
                    )
                    val updatePkt = sim.awaitState(what = "UpdateInventoryItem for wearable") { f ->
                        f.packets.firstOrNull { it.first == Msg.UpdateInventoryItem }
                    }
                    val upd = parseUpdateInventoryItem(updatePkt.second)
                    sim.inject(
                        encodeUpdateCreateInventoryItem(
                            agentId = sim.agent,
                            transactionId = upd.headerTransactionId,
                            callbackId = upd.callbackId,
                            item = InventoryItem(
                                id = upd.itemId,
                                parentId = upd.parentId,
                                name = upd.name,
                                assetType = upd.assetType,
                                invType = upd.invType,
                                description = upd.description,
                                assetId = derivedAsset,
                                flags = upd.flags,
                                creatorId = sim.agent,
                                ownerId = sim.agent,
                                baseMask = InventoryItem.PERM_ALL,
                                ownerMask = InventoryItem.PERM_ALL,
                            ),
                        ),
                    )
                }
                val createdWearable = session.createWearableAsync(
                    folderId = clothingId,
                    wearableType = WearableType.SHIRT,
                    name = "CRC Shirt",
                )
                wearableResponder.join()
                assertEquals(wearableItemId, createdWearable.id)
                assertNotNull(createdWearable.assetId)
                assertEquals(createdWearable.computeCrc32(), createdWearable.crc32)
                val storedWearable = session.inventory.value.findItem(wearableItemId)!!
                assertEquals(storedWearable.computeCrc32(), storedWearable.crc32)
            } finally {
                session.logout()
                sc.cancel()
            }
        }
    }
}
