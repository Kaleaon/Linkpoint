package app.linkpoint.core

import app.linkpoint.core.llsd.LlsdBinary
import app.linkpoint.core.net.*
import app.linkpoint.core.scene.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.Deflater
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.sqrt

/** Minimal binary-LLSD writer for building fixtures. */
private class B {
    val out = ByteArrayOutputStream()
    fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
    fun i32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
    fun key(k: String) = apply {
        raw('k'.code).i32(k.length)
        out.write(k.toByteArray())
    }
    fun int(v: Int) = apply { raw('i'.code).i32(v) }
    fun real(v: Double) = apply {
        raw('r'.code)
        out.write(ByteBuffer.allocate(8).putDouble(v).array())
    }
    fun bin(b: ByteArray) = apply {
        raw('b'.code).i32(b.size)
        out.write(b)
    }
    fun bool(v: Boolean) = raw(if (v) '1'.code else '0'.code)
    fun map(n: Int) = raw('{'.code).i32(n)
    fun endMap() = raw('}'.code)
    fun arr(n: Int) = raw('['.code).i32(n)
    fun endArr() = raw(']'.code)
    fun bytes() = out.toByteArray()
}

private fun u16s(vararg v: Int): ByteArray {
    val o = ByteArrayOutputStream()
    for (x in v) {
        o.write(x and 0xFF)
        o.write(x ushr 8)
    }
    return o.toByteArray()
}

private fun deflate(b: ByteArray): ByteArray {
    val d = Deflater()
    d.setInput(b)
    d.finish()
    val out = ByteArrayOutputStream()
    val buf = ByteArray(1024)
    while (!d.finished()) out.write(buf, 0, d.deflate(buf))
    d.end()
    return out.toByteArray()
}

class MeshAndSceneTest {
    private fun meshAsset(): ByteArray {
        // One submesh: a single triangle spanning the unit cube domain.
        val sub = B().arr(1).map(5)
            .key("Position").bin(u16s(0, 0, 0, 65535, 0, 0, 0, 65535, 0))
            .key("Normal").bin(u16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(u16s(0, 0, 65535, 0, 0, 65535))
            .key("TriangleList").bin(u16s(0, 1, 2))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
        val block = deflate(sub)
        val header = B().map(2).key("high_lod").map(2).key("offset").int(0).key("size").int(block.size).endMap()
            .key("physics_mesh").map(2).key("offset").int(0).key("size").int(0).endMap().endMap().bytes()
        return header + block
    }

    @Test fun meshAssetDecodes() {
        val d = LlMesh.decode(meshAsset())
        assertEquals("high_lod", d.lod)
        val f = d.faces.single()
        assertEquals(3, f.vertexCount)
        assertArrayEquals(intArrayOf(0, 1, 2), f.indices)
        assertEquals(-0.5f, f.positions[0], 1e-4f)
        assertEquals(0.5f, f.positions[3], 1e-4f)
        assertEquals(0.5f, f.positions[7], 1e-4f)
        assertEquals(1f, f.normals[2], 1e-3f)
        assertEquals(1f, f.uvs[2], 1e-4f)
    }

    @Test fun truncatedHighLodFallsBackToALowerOne() {
        // As seen in a real archive: the header promises a high LOD that the file does not contain.
        val sub = B().arr(1).map(3)
            .key("Position").bin(u16s(0, 0, 0, 65535, 0, 0, 0, 65535, 0)).key("TriangleList").bin(u16s(0, 1, 2))
            .key("PositionDomain").map(2).key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr().key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
        val block = deflate(sub)
        val header = B().map(2).key("high_lod").map(2).key("offset").int(block.size).key("size").int(5000).endMap()
            .key("low_lod").map(2).key("offset").int(0).key("size").int(block.size).endMap().endMap().bytes()
        val d = LlMesh.decode(header + block)
        assertEquals("low_lod", d.lod)
        assertEquals(1, d.faces.size)
        // With nothing usable at all it still fails with a normal exception.
        val none = B().map(1).key("high_lod").map(2).key("offset").int(0).key("size").int(5000).endMap().endMap().bytes()
        assertThrows(IllegalArgumentException::class.java) { LlMesh.decode(none) }
    }

    @Test fun meshWithSentinelHeaderDecodes() {
        val raw = meshAsset()
        val withSentinel = "<? LLSD/Binary ?>\n".toByteArray() + raw
        assertEquals(1, LlMesh.decode(withSentinel).faces.size)
    }

    @Test fun malformedMeshesAreRejectedNotCrashed() {
        assertThrows(IllegalArgumentException::class.java) { LlMesh.decode(ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { LlMesh.decode(meshAsset().copyOf(40)) }
        val bad = meshAsset()
        bad[bad.size - 5] = (bad[bad.size - 5] + 1).toByte()
        val _ = runCatching { LlMesh.decode(bad) } // corrupt zlib must throw a normal exception, never hang

        // Truncated notation UUID, out-of-bounds start/binary lengths, and deeply nested containers must fail with IllegalArgumentException.
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse("{'a':u123}".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse(ByteArray(0), start = -1) }
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse(ByteArray(0), start = 1) }
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse("{'a':b(-1)\"\"}".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse("{'a':b(2147483647)\"\"}".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse("{'a':b(10)\"123\"}".toByteArray()) }

        val deepNotation = "{'a':" + "[".repeat(100) + "]".repeat(100) + "}"
        assertThrows(IllegalArgumentException::class.java) { LlsdBinary.parse(deepNotation.toByteArray()) }

        // 6000 nested binary '[' arrays inside a mesh LOD block must throw IllegalArgumentException, not StackOverflowError.
        val deepBlock = B().apply {
            repeat(6000) { arr(1) }
            raw('!'.code)
            repeat(6000) { endArr() }
        }.bytes()
        val deflatedDeep = deflate(deepBlock)
        val deepHeader = B().map(1).key("high_lod").map(2)
            .key("offset").int(0).key("size").int(deflatedDeep.size)
            .endMap().endMap().bytes()
        assertThrows(IllegalArgumentException::class.java) { LlMesh.decode(deepHeader + deflatedDeep) }
    }

    @Test fun notationHeaderParses() {
        val text = "{'version':i1,'high_lod':{'offset':i0,'size':i12},'name':'x y','ok':true}"
        val p = LlsdBinary.parse(text.toByteArray())
        val m = p.value as Map<*, *>
        assertEquals(1, m["version"])
        assertEquals("x y", m["name"])
        assertEquals(true, m["ok"])
        assertEquals(12, ((m["high_lod"] as Map<*, *>)["size"]))
        assertEquals(text.length, p.end)
    }

    // ---- object decoding ------------------------------------------------------------------------

    private fun te(color: Int): ByteArray {
        val w = WireWriter()
        w.uuid(UUID(1, 2)) // default texture
        w.u8(0) // end of texture exceptions
        // default colour (stored inverted), then an exception for face 1 only
        w.bytes(byteArrayOf((255 - 255).toByte(), (255 - 0).toByte(), (255 - 0).toByte(), (255 - 255).toByte()))
        w.u8(0x02).bytes(byteArrayOf((255 - 0).toByte(), (255 - 0).toByte(), (255 - color).toByte(), (255 - 255).toByte())).u8(0)
        w.f32(1f).u8(0) // repeat U
        w.f32(1f).u8(0) // repeat V
        w.u16(0).u8(0).u16(0).u8(0).u16(0).u8(0) // offsets, rotation
        w.u8(0).u8(0) // material
        w.u8(0).u8(0) // media
        w.u8(0).u8(0) // glow
        return w.toByteArray()
    }

    @Test fun textureEntryColoursAreUninvertedAndPerFace() {
        val t = TextureEntry.parse(te(200))!!
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 1f), t.face(0).color, 1e-3f)
        assertEquals(200 / 255f, t.face(1).color[2], 1e-3f)
        assertEquals(UUID(1, 2), t.face(3).textureId)
        assertNull(TextureEntry.parse(ByteArray(4)))
    }

    private fun fullUpdate(
        localId: Long,
        x: Float,
        y: Float,
        z: Float,
        parent: Long = 0,
        crc: Long = 0,
        updateFlags: Long = 0,
    ): ByteArray {
        val motion = WireWriter().vec3(x, y, z).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f).toByteArray()
        val w = WireWriter().u64(0).u16(0).u8(1)
        w.u32(localId).u8(0).uuid(UUID(7, localId)).u32(crc).u8(PCode.PRIM).u8(0).u8(0).vec3(2f, 3f, 4f).bin1(motion)
        w.u32(parent).u32(updateFlags)
        w.u8(0x10).u8(1).u16(0).u16(0).u8(100).u8(100).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u16(0).u16(0).u16(0)
        w.bin2(te(255)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
        w.str1("hello").bytes(ByteArray(4)).str1("").bin1(ByteArray(0)).bin1(ByteArray(0))
        w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
        return w.toByteArray()
    }

    private fun compressedUpdate(
        localId: Long,
        crc: Long,
        updateFlags: Long,
    ): ByteArray {
        val d = WireWriter()
            .uuid(UUID(9, localId))
            .u32(localId)
            .u8(PCode.PRIM)
            .u8(0)
            .u32(crc)
            .u8(0)
            .u8(0)
            .vec3(1f, 1f, 1f)
            .vec3(10f, 20f, 30f)
            .vec3(0f, 0f, 0f)
            .u32(0L)
            .uuid(UUID(0, 0))
            .u8(0) // extra params count
            .u8(0x10).u16(0).u16(0).u8(100).u8(100)
            .u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0)
            .u8(1).u16(0).u16(0).u16(0)
            .u32(0L) // texture entry length
            .toByteArray()
        return WireWriter()
            .u64(0)
            .u16(0)
            .u8(1)
            .u32(updateFlags)
            .bin2(d)
            .toByteArray()
    }

    @Test fun fullObjectUpdateDecodes() {
        val changes = ObjectDecoder.decode(Msg.ObjectUpdate, fullUpdate(42, 10f, 20f, 30f))
        val o = (changes.single() as ObjectChange.Full).obj
        assertEquals(42, o.localId)
        assertEquals(Vec3(10f, 20f, 30f), o.position)
        assertEquals(Vec3(2f, 3f, 4f), o.scale)
        assertEquals("hello", o.text)
        assertEquals(0x10, o.params.pathCurve)
        assertEquals(1, o.params.profileCurve)
        assertEquals(1f, o.params.pathScaleX, 1e-4f)
        assertEquals(1f, o.params.pathEnd, 1e-4f)
        assertNotNull(o.textures)
    }

    @Test fun truncatedUpdateIsDroppedNotThrown() {
        val b = fullUpdate(1, 0f, 0f, 0f)
        assertTrue(ObjectDecoder.decode(Msg.ObjectUpdate, b.copyOf(b.size / 2)).isEmpty())
    }

    @Test fun terseUpdateMovesAnObjectAndUnknownOnesAreRequested() {
        val store = SceneStore()
        store.process(Received(Msg.ObjectUpdate, fullUpdate(5, 1f, 2f, 3f)))
        val targetRot = Quat.aroundZ(1.1f)
        val vel = Vec3(3.5f, -2.25f, 0.5f)
        val acc = Vec3(0.75f, -0.5f, -9.8f)
        val angVel = Vec3(0.1f, -0.2f, 1.5f)
        val plane = app.linkpoint.core.scene.Vec4(0.1f, -0.2f, 0.9746794f, -24.5f)
        val pkt = app.linkpoint.core.mock.ObjectPackets.terse(
            localId = 5L,
            pos = Vec3(77f, 9f, 25f),
            rot = targetRot,
            avatar = true,
            velocity = vel,
            acceleration = acc,
            angularVelocity = angVel,
            collisionPlane = plane,
        )
        assertTrue(store.process(Received(Msg.ImprovedTerseObjectUpdate, pkt)).isEmpty())
        val obj = store.get(5)!!
        assertEquals(77f, obj.position.x, 1e-4f)
        assertEquals(9f, obj.position.y, 1e-4f)
        assertEquals(25f, obj.position.z, 1e-4f)
        assertEquals(targetRot.x, obj.rotation.x, 1e-3f)
        assertEquals(targetRot.y, obj.rotation.y, 1e-3f)
        assertEquals(targetRot.z, obj.rotation.z, 1e-3f)
        assertEquals(targetRot.w, obj.rotation.w, 1e-3f)
        assertEquals(vel.x, obj.velocity.x, 1e-2f)
        assertEquals(vel.y, obj.velocity.y, 1e-2f)
        assertEquals(vel.z, obj.velocity.z, 1e-2f)
        assertEquals(acc.x, obj.acceleration.x, 1e-2f)
        assertEquals(acc.y, obj.acceleration.y, 1e-2f)
        assertEquals(acc.z, obj.acceleration.z, 1e-2f)
        assertEquals(angVel.x, obj.angularVelocity.x, 1e-2f)
        assertEquals(angVel.y, obj.angularVelocity.y, 1e-2f)
        assertEquals(angVel.z, obj.angularVelocity.z, 1e-2f)
        assertEquals(plane, obj.collisionPlane)
        assertEquals(
            listOf(99L),
            store.process(Received(Msg.ImprovedTerseObjectUpdate, app.linkpoint.core.mock.ObjectPackets.terse(99L, Vec3(1f, 9f, 9f)))),
        )
    }

    @Test fun fullUpdateMotionBlocksDecodeAllFourSizes() {
        fun wrapFull(localId: Long, pcode: Int, motion: ByteArray): ByteArray {
            val w = WireWriter().u64(0).u16(0).u8(1)
            w.u32(localId).u8(0).uuid(UUID(8, localId)).u32(0).u8(pcode).u8(0).u8(0).vec3(1f, 1f, 1.9f).bin1(motion)
            w.u32(0).u32(0)
            w.u8(0x10).u8(1).u16(0).u16(0).u8(100).u8(100).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u16(0).u16(0).u16(0)
            w.bin2(ByteArray(0)).bin1(ByteArray(0)).bin2(ByteArray(0)).bin2(ByteArray(0))
            w.str1("").bytes(ByteArray(4)).str1("").bin1(ByteArray(0)).bin1(ByteArray(0))
            w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).f32(0f).u8(0).f32(0f).u8(0).vec3(0f, 0f, 0f).vec3(0f, 0f, 0f)
            return w.toByteArray()
        }
        fun u16(v: Float, lo: Float, hi: Float) = kotlin.math.round((v - lo) / (hi - lo) * 65535f).toInt().coerceIn(0, 65535)

        val rot = Quat.aroundZ(0.8f)
        val plane = app.linkpoint.core.scene.Vec4(0f, 0.25f, 0.9682458f, -22f)
        val pos = Vec3(120f, 130f, 25f)
        val vel = Vec3(4f, -1.5f, 0.25f)
        val acc = Vec3(-0.5f, 1.25f, -9.8f)
        val ang = Vec3(0.2f, 0.3f, -1.1f)

        // 76-byte (avatar uncompressed)
        val m76 = WireWriter()
            .f32(plane.x).f32(plane.y).f32(plane.z).f32(plane.w)
            .vec3(pos.x, pos.y, pos.z).vec3(vel.x, vel.y, vel.z).vec3(acc.x, acc.y, acc.z)
            .vec3(rot.x, rot.y, rot.z).vec3(ang.x, ang.y, ang.z).toByteArray()
        assertEquals(76, m76.size)
        val o76 = (ObjectDecoder.decode(Msg.ObjectUpdate, wrapFull(76, PCode.AVATAR, m76)).single() as ObjectChange.Full).obj
        assertEquals(plane, o76.collisionPlane)
        assertEquals(pos, o76.position)
        assertEquals(vel, o76.velocity)
        assertEquals(acc, o76.acceleration)
        assertEquals(rot.z, o76.rotation.z, 1e-5f)
        assertEquals(rot.w, o76.rotation.w, 1e-5f)
        assertEquals(ang, o76.angularVelocity)

        // 60-byte (object uncompressed)
        val m60 = WireWriter()
            .vec3(pos.x, pos.y, pos.z).vec3(vel.x, vel.y, vel.z).vec3(acc.x, acc.y, acc.z)
            .vec3(rot.x, rot.y, rot.z).vec3(ang.x, ang.y, ang.z).toByteArray()
        assertEquals(60, m60.size)
        val o60 = (ObjectDecoder.decode(Msg.ObjectUpdate, wrapFull(60, PCode.PRIM, m60)).single() as ObjectChange.Full).obj
        assertNull(o60.collisionPlane)
        assertEquals(pos, o60.position)
        assertEquals(vel, o60.velocity)
        assertEquals(acc, o60.acceleration)
        assertEquals(rot.z, o60.rotation.z, 1e-5f)
        assertEquals(ang, o60.angularVelocity)

        // 48-byte (avatar u16-quantized)
        val m48 = WireWriter()
            .f32(plane.x).f32(plane.y).f32(plane.z).f32(plane.w)
            .u16(u16(pos.x, -128f, 384f)).u16(u16(pos.y, -128f, 384f)).u16(u16(pos.z, -256f, 768f))
            .u16(u16(vel.x, -256f, 256f)).u16(u16(vel.y, -256f, 256f)).u16(u16(vel.z, -256f, 256f))
            .u16(u16(acc.x, -64f, 64f)).u16(u16(acc.y, -64f, 64f)).u16(u16(acc.z, -64f, 64f))
            .u16(u16(rot.x, -1f, 1f)).u16(u16(rot.y, -1f, 1f)).u16(u16(rot.z, -1f, 1f)).u16(u16(rot.w, -1f, 1f))
            .u16(u16(ang.x, -64f, 64f)).u16(u16(ang.y, -64f, 64f)).u16(u16(ang.z, -64f, 64f)).toByteArray()
        assertEquals(48, m48.size)
        val o48 = (ObjectDecoder.decode(Msg.ObjectUpdate, wrapFull(48, PCode.AVATAR, m48)).single() as ObjectChange.Full).obj
        assertEquals(plane, o48.collisionPlane)
        assertEquals(pos.x, o48.position.x, 0.02f)
        assertEquals(vel.x, o48.velocity.x, 0.02f)
        assertEquals(acc.z, o48.acceleration.z, 0.01f)
        assertEquals(rot.z, o48.rotation.z, 1e-3f)
        assertEquals(ang.z, o48.angularVelocity.z, 0.01f)

        // 32-byte (object u16-quantized)
        val m32 = WireWriter()
            .u16(u16(pos.x, -128f, 384f)).u16(u16(pos.y, -128f, 384f)).u16(u16(pos.z, -256f, 768f))
            .u16(u16(vel.x, -256f, 256f)).u16(u16(vel.y, -256f, 256f)).u16(u16(vel.z, -256f, 256f))
            .u16(u16(acc.x, -64f, 64f)).u16(u16(acc.y, -64f, 64f)).u16(u16(acc.z, -64f, 64f))
            .u16(u16(rot.x, -1f, 1f)).u16(u16(rot.y, -1f, 1f)).u16(u16(rot.z, -1f, 1f)).u16(u16(rot.w, -1f, 1f))
            .u16(u16(ang.x, -64f, 64f)).u16(u16(ang.y, -64f, 64f)).u16(u16(ang.z, -64f, 64f)).toByteArray()
        assertEquals(32, m32.size)
        val o32 = (ObjectDecoder.decode(Msg.ObjectUpdate, wrapFull(32, PCode.PRIM, m32)).single() as ObjectChange.Full).obj
        assertNull(o32.collisionPlane)
        assertEquals(pos.y, o32.position.y, 0.02f)
        assertEquals(vel.y, o32.velocity.y, 0.02f)
        assertEquals(acc.y, o32.acceleration.y, 0.01f)
        assertEquals(rot.w, o32.rotation.w, 1e-3f)
        assertEquals(ang.x, o32.angularVelocity.x, 0.01f)
    }

    @Test fun killAndCachedMessages() {
        val store = SceneStore()
        val _ = store.process(Received(Msg.ObjectUpdate, fullUpdate(5, 1f, 2f, 3f)))
        val cached = WireWriter().u64(0).u16(0).u8(2).u32(5).u32(0).u32(0).u32(6).u32(0).u32(0).toByteArray()
        assertEquals(listOf(6L), store.process(Received(Msg.ObjectUpdateCached, cached))) // 5 is known, 6 is not
        val _ = store.process(Received(Msg.KillObject, WireWriter().u8(1).u32(5).toByteArray()))
        assertNull(store.get(5))
    }

    @Test fun cachedUpdateValidatesCrcAdoptsUpdateFlagsAndDeduplicates() {
        val fullCrc = 0xDEAD_BEEFL
        val fullFlags = 0x8000_0001L
        val compCrc = 0xCAFE_BABEL
        val compFlags = 0x2000_0004L

        val decodedFull = (ObjectDecoder.decode(Msg.ObjectUpdate, fullUpdate(10, 1f, 2f, 3f, crc = fullCrc, updateFlags = fullFlags)).single() as ObjectChange.Full).obj
        assertEquals(fullCrc, decodedFull.crc)
        assertEquals(fullFlags, decodedFull.updateFlags)

        val decodedComp = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, compressedUpdate(20, crc = compCrc, updateFlags = compFlags)).single() as ObjectChange.Full).obj
        assertEquals(compCrc, decodedComp.crc)
        assertEquals(compFlags, decodedComp.updateFlags)

        val cachedPacket = WireWriter()
            .u64(0).u16(0).u8(2)
            .u32(10).u32(fullCrc).u32(fullFlags)
            .u32(20).u32(compCrc).u32(compFlags)
            .toByteArray()
        val decodedCached = ObjectDecoder.decode(Msg.ObjectUpdateCached, cachedPacket).single() as ObjectChange.NeedsFull
        assertEquals(
            listOf(
                CachedObjectRef(localId = 10L, crc = fullCrc, updateFlags = fullFlags),
                CachedObjectRef(localId = 20L, crc = compCrc, updateFlags = compFlags),
            ),
            decodedCached.entries,
        )

        val store = SceneStore()
        assertTrue(store.process(Received(Msg.ObjectUpdate, fullUpdate(10, 1f, 2f, 3f, crc = fullCrc, updateFlags = fullFlags))).isEmpty())
        assertTrue(store.process(Received(Msg.ObjectUpdateCompressed, compressedUpdate(20, crc = compCrc, updateFlags = compFlags))).isEmpty())

        // Matching CRC and UpdateFlags on both full- and compressed-decoded objects: skip refresh.
        assertTrue(store.process(Received(Msg.ObjectUpdateCached, cachedPacket)).isEmpty())

        // Changed CRC on known object 10 triggers refresh.
        val changedCrcPacket = WireWriter()
            .u64(0).u16(0).u8(1)
            .u32(10).u32(fullCrc + 1L).u32(fullFlags)
            .toByteArray()
        assertEquals(listOf(10L), store.process(Received(Msg.ObjectUpdateCached, changedCrcPacket)))

        // Changed UpdateFlags with matching CRC: no refresh -- the probe's
        // flags are the object's current flags and are adopted in place
        // (official probeCache compares CRC only).
        val changedFlagsPacket = WireWriter()
            .u64(0).u16(0).u8(1)
            .u32(20).u32(compCrc).u32(compFlags xor 0x10L)
            .toByteArray()
        assertTrue(store.process(Received(Msg.ObjectUpdateCached, changedFlagsPacket)).isEmpty())
        assertEquals(compFlags xor 0x10L, store.get(20)!!.updateFlags)

        // Duplicate stale/missing IDs in a single packet are deduplicated while preserving order.
        val duplicatePacket = WireWriter()
            .u64(0).u16(0).u8(5)
            .u32(10).u32(fullCrc + 2L).u32(fullFlags)
            .u32(20).u32(compCrc).u32(compFlags) // unchanged -> omitted
            .u32(30).u32(0x1234L).u32(0L) // unknown -> requested
            .u32(10).u32(fullCrc + 3L).u32(fullFlags) // duplicate stale -> deduplicated
            .u32(30).u32(0x1234L).u32(0L) // duplicate unknown -> deduplicated
            .toByteArray()
        assertEquals(listOf(10L, 30L), store.process(Received(Msg.ObjectUpdateCached, duplicatePacket)))
        // The duplicate packet's entry for 20 carried the original flags, adopted back on the CRC hit.
        assertEquals(compFlags, store.get(20)!!.updateFlags)

        // Once the refreshed object update arrives with the new CRC, a matching cached packet is skipped again.
        assertTrue(store.process(Received(Msg.ObjectUpdate, fullUpdate(10, 1f, 2f, 3f, crc = fullCrc + 1L, updateFlags = fullFlags))).isEmpty())
        assertTrue(store.process(Received(Msg.ObjectUpdateCached, changedCrcPacket)).isEmpty())
    }

    @Test fun linksetChildrenComposeWithTheirParent() {
        val store = SceneStore()
        store.process(Received(Msg.ObjectUpdate, fullUpdate(1, 100f, 100f, 20f)))
        store.process(Received(Msg.ObjectUpdate, fullUpdate(2, 1f, 0f, 0f, parent = 1)))
        val (pos, _) = store.worldTransform(store.get(2)!!)!!
        assertEquals(101f, pos.x, 1e-4f)
        store.process(Received(Msg.KillObject, WireWriter().u8(1).u32(1).toByteArray()))
        assertNull(store.get(1))
        assertNull(store.get(2)) // descendant child prim is cleaned up on root kill
        store.process(Received(Msg.ObjectUpdate, fullUpdate(3, 1f, 0f, 0f, parent = 999)))
        assertNull(store.worldTransform(store.get(3)!!)) // orphan: parent unknown
    }

    // ---- particles ---------------------------------------------------------------------------------

    @Test fun particleBlockDecodesFixedPointFields() {
        val w = WireWriter()
        w.u32(0).u32(1).u8(ParticleParams.PATTERN_EXPLODE)
        w.u16(0).u16(0).u8(0).u8(0)
        w.u16(128) // burst rate 0.5
        w.u16(0) // radius
        w.u16(256).u16(512) // speed 1..2
        w.u8(3)
        repeat(3) { w.u16(256 * 128) } // angular velocity 0
        w.u16(256 * 128).u16(256 * 128).u16(256 * 128 - 128) // acceleration (0, 0, -1)
        w.uuid(UUID(3, 4)).uuid(UUID(0, 0))
        w.u32(0x103) // data flags: interp colour + scale + emissive
        w.u16(256 * 2) // part max age 2 s
        w.bytes(byteArrayOf(-1, 0, 0, -1)).bytes(byteArrayOf(0, 0, -1, 0))
        w.u8(32).u8(32).u8(64).u8(64) // scales 1,1,2,2
        val p = ParticleParams.parse(w.toByteArray())!!
        assertEquals(86, w.toByteArray().size)
        assertEquals(0.5f, p.burstRate, 1e-4f)
        assertEquals(1f, p.burstSpeedMin, 1e-4f)
        assertEquals(2f, p.burstSpeedMax, 1e-4f)
        assertEquals(3, p.burstPartCount)
        assertEquals(-1f, p.partAcceleration.z, 1e-4f)
        assertEquals(UUID(3, 4), p.textureId)
        assertTrue(p.interpColor && p.interpScale && p.emissive)
        assertEquals(2f, p.partMaxAge, 1e-4f)
        assertEquals(2f, p.endScaleX, 1e-4f)
        assertNull(ParticleParams.parse(ByteArray(10)))
    }

    @Test fun emitterBurstsAgesAndDies() {
        val w = WireWriter()
        w.u32(0).u32(0).u8(ParticleParams.PATTERN_EXPLODE).u16(0).u16(0).u8(0).u8(0).u16(128).u16(0).u16(256).u16(512).u8(3)
        repeat(3) { w.u16(256 * 128) }
        repeat(3) { w.u16(256 * 128) }
        w.uuid(UUID(0, 0)).uuid(UUID(0, 0)).u32(0x3).u16(256).bytes(byteArrayOf(-1, -1, -1, -1)).bytes(byteArrayOf(-1, -1, -1, 0)).u8(32).u8(32).u8(32).u8(32)
        val e = ParticleEmitter(ParticleParams.parse(w.toByteArray())!!, seed = 1)
        e.step(0.5f, Vec3(10f, 10f, 10f), Quat.IDENTITY)
        assertEquals(3, e.count)
        val s = e.sprites()
        assertEquals(3, s.size)
        for (i in 1..4) e.step(0.5f, Vec3(10f, 10f, 10f), Quat.IDENTITY)
        assertTrue(e.count <= 400)
        // Particles live 1 s and bursts come every 0.5 s: at steady state about 6 are alive.
        assertTrue("alive=${e.count}", e.count in 3..9)
    }

    private fun coneParticleParams(
        pattern: Int,
        innerAngle: Float,
        outerAngle: Float,
        burstPartCount: Int = 64,
    ): ParticleParams = ParticleParams(
        partFlags = 0L,
        pattern = pattern,
        maxAge = 0f,
        startAge = 0f,
        innerAngle = innerAngle,
        outerAngle = outerAngle,
        burstRate = 0.5f,
        burstRadius = 0f,
        burstSpeedMin = 1f,
        burstSpeedMax = 1f,
        burstPartCount = burstPartCount,
        angularVelocity = Vec3.ZERO,
        partAcceleration = Vec3.ZERO,
        textureId = UUID(0L, 0L),
        targetId = UUID(0L, 0L),
        dataFlags = 0L,
        partMaxAge = 2f,
        startColor = floatArrayOf(1f, 1f, 1f, 1f),
        endColor = floatArrayOf(1f, 1f, 1f, 1f),
        startScaleX = 1f,
        startScaleY = 1f,
        endScaleX = 1f,
        endScaleY = 1f,
    )

    private fun polarAnglesFromZ(sprites: List<ParticleSprite>): List<Float> = sprites.map { s ->
        val len = sqrt(s.x * s.x + s.y * s.y + s.z * s.z)
        assertTrue("expected non-zero displacement, got $len", len > 1e-4f)
        acos((s.z / len).coerceIn(-1f, 1f))
    }

    @Test fun coneEmitterSamplesRadianAnglesForAngleAndAngleConePatterns() {
        for (pattern in listOf(ParticleParams.PATTERN_ANGLE, ParticleParams.PATTERN_ANGLE_CONE)) {
            val emitter = ParticleEmitter(
                coneParticleParams(pattern = pattern, innerAngle = 0.25f, outerAngle = 0.75f),
                seed = 42L,
            )
            emitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
            val angles = polarAnglesFromZ(emitter.sprites())
            assertEquals(64, angles.size)
            for (theta in angles) {
                assertTrue("pattern=$pattern theta=$theta outside [0.25, 0.75]", theta in 0.25f - 1e-4f..0.75f + 1e-4f)
            }
            assertTrue("pattern=$pattern expected angle spread", angles.max() - angles.min() > 0.2f)
        }
    }

    @Test fun coneEmitterNormalizesInvertedAngleBounds() {
        val emitter = ParticleEmitter(
            coneParticleParams(
                pattern = ParticleParams.PATTERN_ANGLE_CONE,
                innerAngle = 0.9f,
                outerAngle = 0.3f,
            ),
            seed = 7L,
        )
        emitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val angles = polarAnglesFromZ(emitter.sprites())
        assertEquals(64, angles.size)
        for (theta in angles) {
            assertTrue("theta=$theta outside [0.3, 0.9]", theta in 0.3f - 1e-4f..0.9f + 1e-4f)
        }
        assertTrue("inverted bounds should not collapse to a single ring", angles.max() - angles.min() > 0.2f)
    }

    @Test fun coneEmitterHandlesEqualBoundsAndClampsAnglesAbovePi() {
        // Equal non-zero bounds emit on a single ring at theta = 0.5 rad.
        val ringEmitter = ParticleEmitter(
            coneParticleParams(
                pattern = ParticleParams.PATTERN_ANGLE_CONE,
                innerAngle = 0.5f,
                outerAngle = 0.5f,
                burstPartCount = 32,
            ),
            seed = 11L,
        )
        ringEmitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val ringAngles = polarAnglesFromZ(ringEmitter.sprites())
        assertEquals(32, ringAngles.size)
        for (theta in ringAngles) {
            assertEquals(0.5f, theta, 1e-4f)
        }

        // Equal zero bounds emit strictly along +Z.
        val axisEmitter = ParticleEmitter(
            coneParticleParams(
                pattern = ParticleParams.PATTERN_ANGLE,
                innerAngle = 0f,
                outerAngle = 0f,
                burstPartCount = 16,
            ),
            seed = 13L,
        )
        axisEmitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val axisSprites = axisEmitter.sprites()
        assertEquals(16, axisSprites.size)
        for (s in axisSprites) {
            assertEquals(0f, s.x, 1e-5f)
            assertEquals(0f, s.y, 1e-5f)
            assertEquals(0.5f, s.z, 1e-5f)
        }

        // Angles above PI clamp to PI without wrapping past -Z.
        val pi = PI.toFloat()
        val partialClampEmitter = ParticleEmitter(
            coneParticleParams(
                pattern = ParticleParams.PATTERN_ANGLE_CONE,
                innerAngle = 2.5f,
                outerAngle = 5.0f,
            ),
            seed = 17L,
        )
        partialClampEmitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val partialAngles = polarAnglesFromZ(partialClampEmitter.sprites())
        assertEquals(64, partialAngles.size)
        for (theta in partialAngles) {
            assertTrue("theta=$theta outside [2.5, PI]", theta in 2.5f - 1e-4f..pi + 1e-4f)
        }
        assertTrue("expected spread in [2.5, PI]", partialAngles.max() - partialAngles.min() > 0.2f)

        val fullClampEmitter = ParticleEmitter(
            coneParticleParams(
                pattern = ParticleParams.PATTERN_ANGLE_CONE,
                innerAngle = 4.0f,
                outerAngle = 6.0f,
                burstPartCount = 16,
            ),
            seed = 19L,
        )
        fullClampEmitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val fullClampSprites = fullClampEmitter.sprites()
        assertEquals(16, fullClampSprites.size)
        for (s in fullClampSprites) {
            assertEquals(0f, s.x, 1e-4f)
            assertEquals(0f, s.y, 1e-4f)
            assertEquals(-0.5f, s.z, 1e-4f)
        }
    }

    @Test fun particleParamsEqualsAndHashCodeUseColorArrayContents() {
        val base = ParticleParams(
            partFlags = 0x01L,
            pattern = ParticleParams.PATTERN_EXPLODE,
            maxAge = 0f,
            startAge = 0f,
            innerAngle = 0.1f,
            outerAngle = 0.5f,
            burstRate = 0.25f,
            burstRadius = 0.5f,
            burstSpeedMin = 1f,
            burstSpeedMax = 2f,
            burstPartCount = 4,
            angularVelocity = Vec3(0f, 0f, 1f),
            partAcceleration = Vec3(0f, 0f, -1f),
            textureId = UUID(1L, 2L),
            targetId = UUID(0L, 0L),
            dataFlags = 0x103L,
            partMaxAge = 2f,
            startColor = floatArrayOf(1f, 0.5f, 0.25f, 1f),
            endColor = floatArrayOf(0f, 0.25f, 1f, 0f),
            startScaleX = 0.5f,
            startScaleY = 0.5f,
            endScaleX = 1f,
            endScaleY = 1f,
            startGlow = 0.2f,
            endGlow = 0.8f,
        )
        val sameContents = base.copy(
            startColor = floatArrayOf(1f, 0.5f, 0.25f, 1f),
            endColor = floatArrayOf(0f, 0.25f, 1f, 0f),
        )
        val diffStartColor = base.copy(startColor = floatArrayOf(0f, 0.5f, 0.25f, 1f))
        val diffEndColor = base.copy(endColor = floatArrayOf(0f, 0.25f, 0.5f, 0f))

        assertEquals(base, sameContents)
        assertEquals(base.hashCode(), sameContents.hashCode())
        assertFalse(base == diffStartColor)
        assertFalse(base.hashCode() == diffStartColor.hashCode())
        assertFalse(base == diffEndColor)
        assertFalse(base.hashCode() == diffEndColor.hashCode())
    }

    @Test fun particleEmitterSpritesPropagateGlowEmissiveFollowVelocityAndVelocity() {
        val params = ParticleParams(
            partFlags = 0L,
            pattern = ParticleParams.PATTERN_DROP,
            maxAge = 0f,
            startAge = 0f,
            innerAngle = 0f,
            outerAngle = 0f,
            burstRate = 0.5f,
            burstRadius = 0f,
            burstSpeedMin = 0f,
            burstSpeedMax = 0f,
            burstPartCount = 1,
            angularVelocity = Vec3.ZERO,
            partAcceleration = Vec3(2f, -4f, 6f),
            textureId = UUID(0L, 0L),
            targetId = UUID(0L, 0L),
            // interpColor (0x001) + followVelocity (0x020) + emissive (0x100)
            dataFlags = 0x121L,
            partMaxAge = 2f,
            startColor = floatArrayOf(1f, 0.5f, 0f, 1f),
            endColor = floatArrayOf(0f, 0.5f, 1f, 0f),
            startScaleX = 1f,
            startScaleY = 1f,
            endScaleX = 1f,
            endScaleY = 1f,
            startGlow = 0.2f,
            endGlow = 0.8f,
        )
        assertTrue(params.interpColor)
        assertTrue(params.followVelocity)
        assertTrue(params.emissive)

        val emitter = ParticleEmitter(params, seed = 42L)
        emitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val sprites = emitter.sprites()
        assertEquals(1, sprites.size)
        val s = sprites.single()
        // At t = 0.5 / 2.0 = 0.25, glow = 0.2 + (0.8 - 0.2) * 0.25 = 0.35
        assertEquals(0.35f, s.glow, 1e-5f)
        assertTrue(s.emissive)
        assertTrue(s.followVelocity)
        // Velocity = acc * dt = (2, -4, 6) * 0.5 = (1, -2, 3)
        assertEquals(1f, s.vx, 1e-5f)
        assertEquals(-2f, s.vy, 1e-5f)
        assertEquals(3f, s.vz, 1e-5f)

        // Without interpColor, glow remains at startGlow and flags reflect dataFlags = 0.
        val staticGlowParams = params.copy(dataFlags = 0L)
        assertFalse(staticGlowParams.interpColor)
        assertFalse(staticGlowParams.followVelocity)
        assertFalse(staticGlowParams.emissive)
        val staticEmitter = ParticleEmitter(staticGlowParams, seed = 42L)
        staticEmitter.step(0.5f, Vec3.ZERO, Quat.IDENTITY)
        val staticSprite = staticEmitter.sprites().single()
        assertEquals(0.2f, staticSprite.glow, 1e-5f)
        assertFalse(staticSprite.emissive)
        assertFalse(staticSprite.followVelocity)
    }
}
