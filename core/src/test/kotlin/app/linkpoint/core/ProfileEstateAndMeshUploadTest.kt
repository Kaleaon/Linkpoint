package app.linkpoint.core

import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshUploadEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class ProfileEstateAndMeshUploadTest {

    @Test
    fun llsdBinaryEncodeRoundTripsComplexStructure() {
        val sampleUuid = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")
        val payload = linkedMapOf<String, Any?>(
            "version" to 1,
            "creator" to "Linkpoint",
            "ok" to true,
            "off" to false,
            "nothing" to null,
            "id" to sampleUuid,
            "ratio" to 2.5,
            "blob" to byteArrayOf(1, 2, 3, 4),
            "list" to listOf("a", 42, sampleUuid),
        )
        val encoded = LlsdBinary.encode(payload, includeSentinel = true)
        val decoded = LlsdBinary.parse(encoded).value as Map<*, *>
        assertEquals(1, decoded["version"])
        assertEquals("Linkpoint", decoded["creator"])
        assertEquals(true, decoded["ok"])
        assertEquals(false, decoded["off"])
        assertEquals(null, decoded["nothing"])
        assertEquals(sampleUuid, decoded["id"])
        assertEquals(2.5, (decoded["ratio"] as Double), 1e-6)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), decoded["blob"] as ByteArray)
        assertEquals(listOf("a", 42, sampleUuid), decoded["list"])
    }

    @Test
    fun colladaModelEncodesToLlMeshAndDecodesViaLlMesh() {
        val dae = """
            <?xml version="1.0" encoding="utf-8"?>
            <COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
              <library_geometries>
                <geometry id="tri-mesh" name="Triangle">
                  <mesh>
                    <source id="pos-src">
                      <float_array id="pos-arr" count="9">0 0 0  1 0 0  0 1 0</float_array>
                      <technique_common><accessor source="#pos-arr" count="3" stride="3"/></technique_common>
                    </source>
                    <source id="uv-src">
                      <float_array id="uv-arr" count="6">0 0  1 0  0 1</float_array>
                      <technique_common><accessor source="#uv-arr" count="3" stride="2"/></technique_common>
                    </source>
                    <vertices id="verts">
                      <input semantic="POSITION" source="#pos-src"/>
                    </vertices>
                    <triangles count="1">
                      <input semantic="VERTEX" source="#verts" offset="0"/>
                      <input semantic="TEXCOORD" source="#uv-src" offset="1"/>
                      <p>0 0 1 1 2 2</p>
                    </triangles>
                  </mesh>
                </geometry>
              </library_geometries>
            </COLLADA>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = MeshUploadEncoder.parseModel(dae, "triangle.dae")
        assertEquals("triangle", parsed.name)
        assertEquals(1, parsed.submeshes.size)
        assertEquals(3, parsed.totalVertices)
        assertEquals(1, parsed.totalTriangles)

        val llMeshBytes = MeshUploadEncoder.encodeToLlMesh(parsed)
        val decoded = LlMesh.decode(llMeshBytes)
        assertEquals("high_lod", decoded.lod)
        assertEquals(1, decoded.faces.size)
        val face = decoded.faces.first()
        assertEquals(3, face.indices.size)
        assertEquals(9, face.positions.size)
        assertEquals(1f, face.positions[3], 1e-3f)
        assertEquals(1f, face.positions[7], 1e-3f)
    }

    @Test
    fun glbBinaryModelEncodesToLlMeshAndDecodesViaLlMesh() {
        val binBuf = ByteBuffer.allocate(36 + 6).order(ByteOrder.LITTLE_ENDIAN)
        // 3 vertices (9 floats = 36 bytes)
        binBuf.putFloat(0f)
        binBuf.putFloat(0f)
        binBuf.putFloat(0f)
        binBuf.putFloat(2f)
        binBuf.putFloat(0f)
        binBuf.putFloat(0f)
        binBuf.putFloat(0f)
        binBuf.putFloat(2f)
        binBuf.putFloat(1f)
        // 3 indices (u16 = 6 bytes, padded to 4-byte alignment -> 8 bytes total with 2 pad)
        binBuf.putShort(0)
        binBuf.putShort(1)
        binBuf.putShort(2)
        val rawBin = binBuf.array().copyOf(44) // 44 is 4-byte aligned

        val jsonStr = """{"asset":{"version":"2.0"},"meshes":[{"name":"QuadTri","primitives":[{"attributes":{"POSITION":0},"indices":1}]}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":6}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5123,"count":3,"type":"SCALAR"}]}"""
        val rawJson = jsonStr.toByteArray(Charsets.UTF_8)
        val paddedJsonLen = (rawJson.size + 3) and 3.inv()
        val paddedJson = ByteArray(paddedJsonLen) { i -> if (i < rawJson.size) rawJson[i] else ' '.code.toByte() }

        val totalLen = 12 + 8 + paddedJson.size + 8 + rawBin.size
        val glb = ByteArrayOutputStream(totalLen)
        fun writeU32Le(v: Int) {
            glb.write(v and 0xFF)
            glb.write((v ushr 8) and 0xFF)
            glb.write((v ushr 16) and 0xFF)
            glb.write((v ushr 24) and 0xFF)
        }
        writeU32Le(0x46546C67) // "glTF"
        writeU32Le(2)
        writeU32Le(totalLen)
        writeU32Le(paddedJson.size)
        writeU32Le(0x4E4F534A) // "JSON"
        glb.write(paddedJson)
        writeU32Le(rawBin.size)
        writeU32Le(0x004E4942) // "BIN"
        glb.write(rawBin)

        val parsed = MeshUploadEncoder.parseModel(glb.toByteArray(), "sample.glb")
        assertEquals(1, parsed.submeshes.size)
        assertEquals(1, parsed.totalTriangles)

        val decoded = LlMesh.decode(MeshUploadEncoder.encodeToLlMesh(parsed))
        assertEquals(1, decoded.faces.size)
        assertEquals(2f, decoded.faces.first().positions[3], 1e-3f)
        assertEquals(1f, decoded.faces.first().positions[8], 1e-3f)
    }

    @Test
    fun profilePicksClassifiedsNotesAndEstateRepliesDecodeCorrectly() {
        val agentId = UUID.randomUUID()
        val targetId = UUID.randomUUID()
        val pickId = UUID.randomUUID()
        val parcelId = UUID.randomUUID()
        val snapId = UUID.randomUUID()

        val notesBody = WireWriter().uuid(agentId).uuid(targetId).str2("Met at Sandbox").toByteArray()
        val notes = Messages.parse(Msg.AvatarNotesReply, notesBody) as Incoming.AvatarNotesReply
        assertEquals(targetId, notes.targetId)
        assertEquals("Met at Sandbox", notes.notes)

        val picksBody = WireWriter().uuid(agentId).uuid(targetId).u8(1).uuid(pickId).str1("Favorite Beach").toByteArray()
        val picks = Messages.parse(Msg.AvatarPicksReply, picksBody) as Incoming.AvatarPicksReply
        assertEquals(1, picks.picks.size)
        assertEquals("Favorite Beach", picks.picks.first().name)

        val pickInfoBody = WireWriter()
            .uuid(agentId)
            .uuid(pickId).uuid(targetId).bool(true).uuid(parcelId)
            .str1("Beach Pick").str2("Great sunset view").uuid(snapId)
            .str1("Resident").str1("Original").str1("Ahern")
            .vec3d(256128.0, 256064.0, 22.5)
            .s32(0).bool(true)
            .toByteArray()
        val pickInfo = Messages.parse(Msg.PickInfoReply, pickInfoBody) as Incoming.PickInfoReply
        assertEquals("Ahern", pickInfo.detail.simName)
        assertEquals(256128.0, pickInfo.detail.posGlobalX, 1e-4)

        val classId = UUID.randomUUID()
        val classListBody = WireWriter().uuid(agentId).uuid(targetId).u8(1).uuid(classId).str1("Shop Sale").toByteArray()
        val classList = Messages.parse(Msg.AvatarClassifiedReply, classListBody) as Incoming.AvatarClassifiedReply
        assertEquals("Shop Sale", classList.classifieds.first().name)

        val classInfoBody = WireWriter()
            .uuid(agentId)
            .uuid(classId).uuid(targetId).u32(1000L).u32(2000L).u32(3L)
            .str1("Shop Sale").str2("50% off furniture").uuid(parcelId).u32(1L).uuid(snapId)
            .str1("Sandstone").vec3d(1000.0, 2000.0, 30.0).str1("Main Mall")
            .u8(2).s32(75)
            .toByteArray()
        val classInfo = Messages.parse(Msg.ClassifiedInfoReply, classInfoBody) as Incoming.ClassifiedInfoReply
        assertEquals(75, classInfo.detail.priceForListing)
        assertEquals("Main Mall", classInfo.detail.parcelName)

        val covId = UUID.randomUUID()
        val ownerId = UUID.randomUUID()
        val covBody = WireWriter().uuid(covId).u32(1700000000L).str1("Emerald Estate").uuid(ownerId).toByteArray()
        val cov = Messages.parse(Msg.EstateCovenantReply, covBody) as Incoming.EstateCovenantReply
        assertEquals("Emerald Estate", cov.info.estateName)
        assertEquals(covId, cov.info.covenantId)
    }

    @Test
    fun landBuyDeedAndEstateOwnerMessagesEncodeCleanly() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val deed = Messages.parcelDeedToGroup(agentId, sessionId, groupId, localId = 42)
        assertEquals(Msg.ParcelDeedToGroup, deed.id)
        val dr = WireReader(deed.body)
        assertEquals(agentId, dr.uuid())
        assertEquals(sessionId, dr.uuid())
        assertEquals(groupId, dr.uuid())
        assertEquals(42, dr.s32())

        val buy = Messages.parcelBuy(agentId, sessionId, localId = 7, price = 500, area = 512)
        assertEquals(Msg.ParcelBuy, buy.id)
        assertNotNull(buy.body)

        val estateCmd = Messages.estateOwnerMessage(agentId, sessionId, "restart", listOf("120"))
        assertEquals(Msg.EstateOwnerMessage, estateCmd.id)
        assertTrue(estateCmd.reliable)
    }

    @Test
    fun avatarPropertiesReplyAndUpdatePreserveFirstLifeFields() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val avatarId = UUID.randomUUID()
        val imageId = UUID.randomUUID()
        val flImageId = UUID.randomUUID()
        val partnerId = UUID.randomUUID()

        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(avatarId)
            .uuid(imageId)
            .uuid(flImageId)
            .uuid(partnerId)
            .str2("Builder & explorer in Second Life.")
            .str1("Coffee drinker in First Life.")
            .str1("2018-04-12")
            .str1("https://example.org/resident")
            .bin1(byteArrayOf())
            .u32(0x10L)
            .toByteArray()

        val decoded = Messages.parse(Msg.AvatarPropertiesReply, replyBody) as Incoming.AvatarProperties
        assertEquals(avatarId, decoded.avatarId)
        assertEquals(imageId, decoded.imageId)
        assertEquals(flImageId, decoded.flImageId)
        assertEquals(partnerId, decoded.partnerId)
        assertEquals("Builder & explorer in Second Life.", decoded.aboutText)
        assertEquals("Coffee drinker in First Life.", decoded.flAboutText)
        assertEquals("2018-04-12", decoded.bornOn)
        assertEquals("https://example.org/resident", decoded.profileUrl)
        assertEquals(0x10L, decoded.flags)

        val update = Messages.avatarPropertiesUpdate(
            agentId = agentId,
            sessionId = sessionId,
            imageId = imageId,
            flImageId = flImageId,
            aboutText = "Updated SL bio",
            flAboutText = "Updated FL bio",
            allowPublish = true,
            maturePublish = false,
            profileUrl = "https://example.org/updated",
        )
        assertEquals(Msg.AvatarPropertiesUpdate, update.id)
        assertTrue(update.reliable)
        val ur = WireReader(update.body)
        assertEquals(agentId, ur.uuid())
        assertEquals(sessionId, ur.uuid())
        assertEquals(imageId, ur.uuid())
        assertEquals(flImageId, ur.uuid())
        assertEquals("Updated SL bio", ur.str2())
        assertEquals("Updated FL bio", ur.str1())
        assertEquals(true, ur.bool())
        assertEquals(false, ur.bool())
        assertEquals("https://example.org/updated", ur.str1())
    }

    @Test
    fun pickAndClassifiedUpdateMessagesEncodeFullDesktopParityFields() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val pickId = UUID.randomUUID()
        val parcelId = UUID.randomUUID()
        val snapId = UUID.randomUUID()

        val pickMsg = Messages.pickInfoUpdate(
            agentId = agentId,
            sessionId = sessionId,
            pickId = pickId,
            creatorId = agentId,
            parcelId = parcelId,
            name = "Sunset Pier",
            desc = "Updated pick description",
            snapshotId = snapId,
            posGlobalX = 256100.0,
            posGlobalY = 256200.0,
            posGlobalZ = 24.5,
        )
        assertEquals(Msg.PickInfoUpdate, pickMsg.id)
        val pr = WireReader(pickMsg.body)
        assertEquals(agentId, pr.uuid())
        assertEquals(sessionId, pr.uuid())
        assertEquals(pickId, pr.uuid())
        assertEquals(agentId, pr.uuid())
        assertEquals(false, pr.bool())
        assertEquals(parcelId, pr.uuid())
        assertEquals("Sunset Pier", pr.str1())
        assertEquals("Updated pick description", pr.str2())
        assertEquals(snapId, pr.uuid())
        val pPos = pr.vec3d()
        assertEquals(256100.0, pPos[0], 1e-4)
        assertEquals(256200.0, pPos[1], 1e-4)
        assertEquals(24.5, pPos[2], 1e-4)

        val adId = UUID.randomUUID()
        val adMsg = Messages.classifiedInfoUpdate(
            agentId = agentId,
            sessionId = sessionId,
            classifiedId = adId,
            category = 4L,
            name = "Grand Opening",
            desc = "Special event listing",
            parcelId = parcelId,
            snapshotId = snapId,
            posGlobalX = 128000.0,
            posGlobalY = 128512.0,
            posGlobalZ = 31.0,
            classifiedFlags = 0x22,
            priceForListing = 150,
        )
        assertEquals(Msg.ClassifiedInfoUpdate, adMsg.id)
        val ar = WireReader(adMsg.body)
        assertEquals(agentId, ar.uuid())
        assertEquals(sessionId, ar.uuid())
        assertEquals(adId, ar.uuid())
        assertEquals(4L, ar.u32())
        assertEquals("Grand Opening", ar.str1())
        assertEquals("Special event listing", ar.str2())
        assertEquals(parcelId, ar.uuid())
        assertEquals(0L, ar.u32())
        assertEquals(snapId, ar.uuid())
        val aPos = ar.vec3d()
        assertEquals(128000.0, aPos[0], 1e-4)
        assertEquals(128512.0, aPos[1], 1e-4)
        assertEquals(31.0, aPos[2], 1e-4)
        assertEquals(0x22, ar.u8())
        assertEquals(150, ar.s32())
    }
}
