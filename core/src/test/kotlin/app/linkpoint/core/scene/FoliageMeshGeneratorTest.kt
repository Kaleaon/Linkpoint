package app.linkpoint.core.scene

import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

class FoliageMeshGeneratorTest {

    @Test
    fun `ObjectDecoder extracts species byte from full ObjectUpdate for TREE, NEW_TREE, and GRASS`() {
        val cases = listOf(
            Triple(PCode.TREE, 1, 101L),
            Triple(PCode.NEW_TREE, 14, 102L),
            Triple(PCode.GRASS, 4, 103L),
        )
        for ((pcode, species, localId) in cases) {
            val packet = buildFullObjectUpdate(localId = localId, pcode = pcode, dataBytes = byteArrayOf(species.toByte()))
            val changes = ObjectDecoder.decode(Msg.ObjectUpdate, packet)
            assertEquals(1, changes.size)
            val obj = (changes.single() as ObjectChange.Full).obj
            assertEquals(pcode, obj.pcode)
            assertEquals("Expected species $species for pcode $pcode", species, obj.treeSpecies)
            assertTrue(obj.isFoliage)
        }

        // Non-foliage prim must keep treeSpecies = null even if Data carries bytes.
        val primPacket = buildFullObjectUpdate(localId = 104L, pcode = PCode.PRIM, dataBytes = byteArrayOf(7))
        val primObj = (ObjectDecoder.decode(Msg.ObjectUpdate, primPacket).single() as ObjectChange.Full).obj
        assertNull(primObj.treeSpecies)
    }

    @Test
    fun `ObjectDecoder extracts species byte from ObjectUpdateCompressed for TREE, NEW_TREE, and GRASS`() {
        val cases = listOf(
            Triple(PCode.TREE, 3, 201L),
            Triple(PCode.NEW_TREE, 11, 202L),
            Triple(PCode.GRASS, 5, 203L),
        )
        for ((pcode, species, localId) in cases) {
            val packet = buildCompressedObjectUpdate(localId = localId, pcode = pcode, flags = 0x02L, speciesByte = species)
            val changes = ObjectDecoder.decode(Msg.ObjectUpdateCompressed, packet)
            assertEquals(1, changes.size)
            val obj = (changes.single() as ObjectChange.Full).obj
            assertEquals(pcode, obj.pcode)
            assertEquals("Expected species $species for compressed pcode $pcode", species, obj.treeSpecies)
        }

        // Scratchpad flag (0x01) fallback for grass species byte.
        val scratchPacket = buildCompressedObjectUpdate(localId = 204L, pcode = PCode.GRASS, flags = 0x01L, speciesByte = 2)
        val scratchObj = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, scratchPacket).single() as ObjectChange.Full).obj
        assertEquals(2, scratchObj.treeSpecies)

        // Prim with tree flag ignored cleanly.
        val primPacket = buildCompressedObjectUpdate(localId = 205L, pcode = PCode.PRIM, flags = 0x02L, speciesByte = 9)
        val primObj = (ObjectDecoder.decode(Msg.ObjectUpdateCompressed, primPacket).single() as ObjectChange.Full).obj
        assertNull(primObj.treeSpecies)
    }

    @Test
    fun `FoliageMeshGenerator builds valid geometry for all standard tree species and unknown fallbacks`() {
        val testSpecies = (0..20).toList() + listOf(-1, 42, 255)
        for (species in testSpecies) {
            for (tier in 0..3) {
                val faces = FoliageMeshGenerator.buildTree(species, detailTier = tier)
                assertEquals("Tree species $species tier $tier should emit 2 faces (trunk + foliage)", 2, faces.size)
                assertEquals(FoliageMeshGenerator.FACE_TRUNK, faces[0].faceIndex)
                assertEquals(FoliageMeshGenerator.FACE_FOLIAGE, faces[1].faceIndex)
                assertValidMeshFaces(faces, "tree species=$species tier=$tier")

                val totalVerts = faces.sumOf { it.vertexCount }
                val totalTris = faces.sumOf { it.indices.size / 3 }
                assertTrue(
                    "Tree species $species tier $tier vertices ($totalVerts) exceeded cap ${FoliageMeshGenerator.MAX_VERTICES_BY_TIER[tier]}",
                    totalVerts <= FoliageMeshGenerator.MAX_VERTICES_BY_TIER[tier],
                )
                assertTrue(
                    "Tree species $species tier $tier triangles ($totalTris) exceeded cap ${FoliageMeshGenerator.MAX_TRIANGLES_BY_TIER[tier]}",
                    totalTris <= FoliageMeshGenerator.MAX_TRIANGLES_BY_TIER[tier],
                )
            }
        }

        // Null species falls back safely to default Pine 1.
        val nullFaces = FoliageMeshGenerator.buildTree(null, detailTier = 2)
        assertValidMeshFaces(nullFaces, "tree species=null tier=2")
        assertEquals(2, nullFaces.size)

        // Distant LOD tier must use strictly fewer triangles than highest LOD tier.
        val oakLow = FoliageMeshGenerator.buildTree(1, detailTier = 0).sumOf { it.indices.size / 3 }
        val oakHigh = FoliageMeshGenerator.buildTree(1, detailTier = 3).sumOf { it.indices.size / 3 }
        assertTrue("Expected low LOD ($oakLow tris) < high LOD ($oakHigh tris)", oakLow < oakHigh)
    }

    @Test
    fun `FoliageMeshGenerator builds valid grass geometry with terrain conformance and plane fallback`() {
        val testSpecies = (0..5).toList() + listOf(-1, 99, 255)
        for (species in testSpecies) {
            val obj = SimObject(
                localId = 300L + species,
                pcode = PCode.GRASS,
                treeSpecies = species,
                position = Vec3(32f, 32f, 20f),
                scale = Vec3(4f, 4f, 1.5f),
            )
            for (tier in 0..3) {
                val faces = FoliageMeshGenerator.buildGrass(obj, detailTier = tier, heightmap = null)
                assertEquals("Grass species $species tier $tier should emit 1 face", 1, faces.size)
                assertValidMeshFaces(faces, "grass species=$species tier=$tier")
                val totalVerts = faces.sumOf { it.vertexCount }
                val totalTris = faces.sumOf { it.indices.size / 3 }
                assertTrue(totalVerts <= FoliageMeshGenerator.MAX_VERTICES_BY_TIER[tier])
                assertTrue(totalTris <= FoliageMeshGenerator.MAX_TRIANGLES_BY_TIER[tier])
            }
        }

        // Terrain heightmap conformance shifts blade base Z relative to object plane.
        val heightmap = Heightmap()
        val patchHeights = FloatArray(16 * 16) { 23.0f } // 3.0m above object Z = 20.0m
        heightmap.put(TerrainPatch(2, 2, patchHeights)) // covers x=[32..47], y=[32..47]

        val grassObj = SimObject(
            localId = 400L,
            pcode = PCode.GRASS,
            treeSpecies = 1,
            position = Vec3(36f, 36f, 20f),
            scale = Vec3(4f, 4f, 2f),
        )
        val flatFaces = FoliageMeshGenerator.buildGrass(grassObj, detailTier = 2, heightmap = null)
        val conformedFaces = FoliageMeshGenerator.buildGrass(grassObj, detailTier = 2, heightmap = heightmap)
        assertValidMeshFaces(conformedFaces, "terrain-conformed grass")

        val flatMinZ = minZ(flatFaces)
        val conformedMinZ = minZ(conformedFaces)
        assertEquals("Null heightmap should rest grass base at local -0.5", -0.5f, flatMinZ, 1e-4f)
        val conformedWorldBaseZ = grassObj.position.z + conformedMinZ * grassObj.scale.z
        assertEquals(
            "Terrain-conformed grass world base Z should match terrainZ",
            23.0f,
            conformedWorldBaseZ,
            1e-4f,
        )
        assertEquals(0L, FoliageMeshGenerator.terrainConformanceKey(grassObj, null))
        assertTrue(FoliageMeshGenerator.terrainConformanceKey(grassObj, heightmap) != 0L)
    }

    @Test
    fun `FoliageMeshGenerator grass base height matches terrainZ when object Z equals terrainZ, falls back on null heightmap, and clamps extreme offsets`() {
        val terrainZ = 25.0f
        val heightmap = Heightmap()
        heightmap.put(TerrainPatch(2, 2, FloatArray(16 * 16) { terrainZ })) // covers x=[32..47], y=[32..47]

        // obj.position.z == terrainZ with scale.z = 2.0f -> local base Z is 0.0f, world base Z is terrainZ.
        val levelGrass = SimObject(
            localId = 410L,
            pcode = PCode.GRASS,
            treeSpecies = 0,
            position = Vec3(36f, 36f, terrainZ),
            scale = Vec3(4f, 4f, 2.0f),
        )
        val levelFaces = FoliageMeshGenerator.buildGrass(levelGrass, detailTier = 2, heightmap = heightmap)
        assertValidMeshFaces(levelFaces, "level terrain-conformed grass")
        val levelMinZ = minZ(levelFaces)
        assertEquals("Expected local base Z = 0.0f when position.z == terrainZ", 0.0f, levelMinZ, 1e-4f)
        assertEquals(
            "Expected world base Z to match terrainZ when position.z == terrainZ",
            terrainZ,
            levelGrass.position.z + levelMinZ * levelGrass.scale.z,
            1e-4f,
        )

        // Null heightmap fallback keeps blade base at local -0.5f.
        val nullHeightmapFaces = FoliageMeshGenerator.buildGrass(levelGrass, detailTier = 2, heightmap = null)
        assertValidMeshFaces(nullHeightmapFaces, "null-heightmap grass fallback")
        assertEquals(-0.5f, minZ(nullHeightmapFaces), 1e-4f)

        // Extreme positive delta clamps to +MAX_LOCAL_TERRAIN_Z_OFFSET.
        val lowObj = levelGrass.copy(localId = 411L, position = Vec3(36f, 36f, terrainZ - 50.0f))
        val clampedHighFaces = FoliageMeshGenerator.buildGrass(lowObj, detailTier = 2, heightmap = heightmap)
        assertValidMeshFaces(clampedHighFaces, "clamped-high grass")
        assertEquals(FoliageMeshGenerator.MAX_LOCAL_TERRAIN_Z_OFFSET, minZ(clampedHighFaces), 1e-4f)

        // Extreme negative delta clamps to -MAX_LOCAL_TERRAIN_Z_OFFSET.
        val highObj = levelGrass.copy(localId = 412L, position = Vec3(36f, 36f, terrainZ + 50.0f))
        val clampedLowFaces = FoliageMeshGenerator.buildGrass(highObj, detailTier = 2, heightmap = heightmap)
        assertValidMeshFaces(clampedLowFaces, "clamped-low grass")
        assertEquals(-FoliageMeshGenerator.MAX_LOCAL_TERRAIN_Z_OFFSET, minZ(clampedLowFaces), 1e-4f)
    }

    @Test
    fun `WorldPicker raycasts hit system TREE, NEW_TREE, and GRASS objects`() {
        val scene = SceneStore()
        val tree = SimObject(
            localId = 501L,
            fullId = UUID(0L, 501L),
            pcode = PCode.TREE,
            treeSpecies = 1,
            position = Vec3(10f, 0f, 10f),
            scale = Vec3(4f, 4f, 8f),
        )
        val newTree = SimObject(
            localId = 502L,
            fullId = UUID(0L, 502L),
            pcode = PCode.NEW_TREE,
            treeSpecies = 0,
            position = Vec3(20f, 0f, 10f),
            scale = Vec3(4f, 4f, 8f),
        )
        val grass = SimObject(
            localId = 503L,
            fullId = UUID(0L, 503L),
            pcode = PCode.GRASS,
            treeSpecies = 2,
            position = Vec3(30f, 0f, 10f),
            scale = Vec3(4f, 4f, 2f),
        )
        scene.putForTest(tree)
        scene.putForTest(newTree)
        scene.putForTest(grass)

        val hitTree = WorldPicker.pick(Ray3(Vec3(10f, -10f, 10f), Vec3(0f, 1f, 0f)), scene)
        assertNotNull("Ray should hit PCode.TREE", hitTree)
        assertEquals(501L, hitTree!!.obj.localId)

        val hitNewTree = WorldPicker.pick(Ray3(Vec3(20f, -10f, 10f), Vec3(0f, 1f, 0f)), scene)
        assertNotNull("Ray should hit PCode.NEW_TREE", hitNewTree)
        assertEquals(502L, hitNewTree!!.obj.localId)

        val hitGrass = WorldPicker.pick(Ray3(Vec3(30f, -10f, 9.7f), Vec3(0f, 1f, 0f)), scene)
        assertNotNull("Ray should hit PCode.GRASS", hitGrass)
        assertEquals(503L, hitGrass!!.obj.localId)
    }

    @Test
    fun `terrainConformanceKey changes on grass position, rotation, and scale edits and stays 0L for trees or missing heightmap`() {
        val heightmap = Heightmap()
        heightmap.put(TerrainPatch(2, 2, FloatArray(16 * 16) { 22.0f })) // covers x=[32..47], y=[32..47]

        val baseGrass = SimObject(
            localId = 601L,
            pcode = PCode.GRASS,
            treeSpecies = 1,
            position = Vec3(36f, 36f, 22f),
            rotation = Quat(0f, 0f, 0f, 1f),
            scale = Vec3(4f, 4f, 2f),
        )
        val baseKey = FoliageMeshGenerator.terrainConformanceKey(baseGrass, heightmap)
        assertNotEquals("Grass on loaded terrain should produce non-zero key", 0L, baseKey)

        // Position changes on X, Y, Z must invalidate the key.
        assertNotEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(position = Vec3(37f, 36f, 22f)), heightmap))
        assertNotEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(position = Vec3(36f, 37f, 22f)), heightmap))
        assertNotEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(position = Vec3(36f, 36f, 22.5f)), heightmap))

        // Rotation changes must invalidate the key.
        assertNotEquals(
            baseKey,
            FoliageMeshGenerator.terrainConformanceKey(
                baseGrass.copy(rotation = Quat(0f, 0f, 0.70710677f, 0.70710677f)),
                heightmap,
            ),
        )

        // Scale changes on X, Y, Z must invalidate the key.
        assertNotEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(scale = Vec3(5f, 4f, 2f)), heightmap))
        assertNotEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(scale = Vec3(4f, 5f, 2f)), heightmap))
        assertNotEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(scale = Vec3(4f, 4f, 3f)), heightmap))

        // Negative zero (-0.0f) must normalize to +0.0f so identical transforms produce the exact same key.
        val negZeroGrass = baseGrass.copy(
            position = Vec3(36f, 36f, 22f),
            rotation = Quat(-0.0f, -0.0f, -0.0f, 1f),
            scale = Vec3(4f, 4f, 2f),
        )
        assertEquals(baseKey, FoliageMeshGenerator.terrainConformanceKey(negZeroGrass, heightmap))

        val zeroPosHeightmap = Heightmap()
        zeroPosHeightmap.put(TerrainPatch(0, 0, FloatArray(16 * 16) { 0f }))
        val posZeroOrigin = baseGrass.copy(
            position = Vec3(0.0f, 0.0f, 0.0f),
            rotation = Quat(0.0f, 0.0f, 0.0f, 1.0f),
            scale = Vec3(0.0f, 0.0f, 0.0f),
        )
        val negZeroOrigin = baseGrass.copy(
            position = Vec3(-0.0f, -0.0f, -0.0f),
            rotation = Quat(-0.0f, -0.0f, -0.0f, 1.0f),
            scale = Vec3(-0.0f, -0.0f, -0.0f),
        )
        assertEquals(
            FoliageMeshGenerator.terrainConformanceKey(posZeroOrigin, zeroPosHeightmap),
            FoliageMeshGenerator.terrainConformanceKey(negZeroOrigin, zeroPosHeightmap),
        )

        // Trees, null heightmap, and unloaded terrain cells must keep returning 0L.
        assertEquals(0L, FoliageMeshGenerator.terrainConformanceKey(baseGrass, null))
        assertEquals(0L, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(position = Vec3(100f, 100f, 22f)), heightmap))
        assertEquals(0L, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(pcode = PCode.TREE), heightmap))
        assertEquals(0L, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(pcode = PCode.NEW_TREE), heightmap))
        assertEquals(0L, FoliageMeshGenerator.terrainConformanceKey(baseGrass.copy(pcode = PCode.PRIM), heightmap))
    }

    private fun minZ(faces: List<MeshFace>): Float {
        var minVal = Float.POSITIVE_INFINITY
        for (face in faces) {
            for (i in 0 until face.vertexCount) {
                val z = face.positions[i * 3 + 2]
                if (z < minVal) minVal = z
            }
        }
        return minVal
    }

    private fun assertValidMeshFaces(faces: List<MeshFace>, label: String) {
        assertTrue("$label: faces must not be empty", faces.isNotEmpty())
        for (face in faces) {
            assertTrue("$label face ${face.faceIndex}: vertexCount must be > 0", face.vertexCount > 0)
            assertTrue("$label face ${face.faceIndex}: indices must be non-empty", face.indices.isNotEmpty())
            assertEquals("$label face ${face.faceIndex}: indices must be triangle multiples", 0, face.indices.size % 3)
            assertEquals(face.vertexCount * 3, face.positions.size)
            assertEquals(face.vertexCount * 3, face.normals.size)
            assertEquals(face.vertexCount * 2, face.uvs.size)
            for (p in face.positions) {
                assertTrue("$label: non-finite position $p", p.isFinite())
            }
            for (i in 0 until face.vertexCount) {
                val nx = face.normals[i * 3]
                val ny = face.normals[i * 3 + 1]
                val nz = face.normals[i * 3 + 2]
                assertTrue("$label: non-finite normal", nx.isFinite() && ny.isFinite() && nz.isFinite())
                val len = sqrt(nx * nx + ny * ny + nz * nz)
                assertTrue("$label: normal length $len should be ~1", abs(len - 1f) < 1e-2f)
            }
            for (u in face.uvs) {
                assertTrue("$label: non-finite UV $u", u.isFinite())
            }
            for (idx in face.indices) {
                assertTrue("$label: index $idx out of bounds [0, ${face.vertexCount})", idx in 0 until face.vertexCount)
            }
        }
    }

    private fun buildFullObjectUpdate(localId: Long, pcode: Int, dataBytes: ByteArray): ByteArray {
        val w = WireWriter()
        w.u64(1L) // region handle
        w.u16(0) // time dilation
        w.u8(1) // object count
        w.u32(localId)
        w.u8(0) // state
        w.uuid(UUID(1L, localId))
        w.u32(0L) // crc
        w.u8(pcode)
        w.u8(0) // material
        w.u8(ClickAction.TOUCH)
        w.vec3(3f, 3f, 6f)
        w.bin1(ByteArray(0)) // object data (motion)
        w.u32(0L) // parent
        w.u32(0L) // update flags
        w.u8(0x10) // pathCurve
        w.u8(1) // profileCurve
        w.u16(0) // pathBegin
        w.u16(0) // pathEnd
        w.u8(100) // pathScaleX
        w.u8(100) // pathScaleY
        w.u8(0) // shearX
        w.u8(0) // shearY
        w.u8(0) // twist
        w.u8(0) // twistBegin
        w.u8(0) // radiusOffset
        w.u8(0) // taperX
        w.u8(0) // taperY
        w.u8(0) // revolutions
        w.u8(0) // skew
        w.u16(0) // profileBegin
        w.u16(0) // profileEnd
        w.u16(0) // hollow
        w.bin2(ByteArray(0)) // texture entry
        w.bin1(ByteArray(0)) // texture anim
        w.bin2(ByteArray(0)) // name value
        w.bin2(dataBytes) // Data (1-byte species for tree/grass)
        w.str1("") // text
        w.bytes(byteArrayOf(0, 0, 0, 0)) // textColor
        w.str1("") // mediaUrl
        w.bin1(ByteArray(0)) // ps
        w.bin1(ByteArray(0)) // extraParams
        w.uuid(UUID(0L, 0L)) // soundId
        w.uuid(UUID(0L, 0L)) // soundOwner
        w.f32(0f) // gain
        w.u8(0) // soundFlags
        w.f32(0f) // soundRadius
        w.u8(0) // jointType
        w.vec3(0f, 0f, 0f)
        w.vec3(0f, 0f, 0f)
        return w.toByteArray()
    }

    private fun buildCompressedObjectUpdate(
        localId: Long,
        pcode: Int,
        flags: Long,
        speciesByte: Int,
    ): ByteArray {
        val inner = ByteArrayOutputStream()
        fun writeU8(v: Int) = inner.write(v and 0xFF)
        fun writeU16(v: Int) {
            inner.write(v and 0xFF)
            inner.write((v ushr 8) and 0xFF)
        }
        fun writeU32(v: Long) {
            val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt())
            inner.write(bb.array())
        }
        fun writeF32(v: Float) {
            val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v)
            inner.write(bb.array())
        }
        fun writeUuid(u: UUID) {
            val bb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits)
            inner.write(bb.array())
        }

        writeUuid(UUID(2L, localId))
        writeU32(localId)
        writeU8(pcode)
        writeU8(0) // state
        writeU32(0L) // crc
        writeU8(0) // material
        writeU8(ClickAction.TOUCH)
        writeF32(3f)
        writeF32(3f)
        writeF32(6f) // scale
        writeF32(12f)
        writeF32(14f)
        writeF32(22f) // pos
        writeF32(0f)
        writeF32(0f)
        writeF32(0f) // packed rot
        writeU32(flags)
        writeUuid(UUID(0L, 0L)) // ownerId
        if (flags and 0x02L != 0L) {
            writeU8(speciesByte)
        } else if (flags and 0x01L != 0L) {
            writeU8(1)
            writeU8(speciesByte)
        }
        writeU8(0) // extraParams count
        writeU8(0x10) // pathCurve
        writeU16(0)
        writeU16(0) // pathBegin, pathEnd
        writeU8(100)
        writeU8(100) // sx, sy
        writeU8(0)
        writeU8(0)
        writeU8(0)
        writeU8(0)
        writeU8(0)
        writeU8(0)
        writeU8(0) // shear/twist/ro/taper
        writeU8(0)
        writeU8(0) // rev, skew
        writeU8(1) // profileCurve
        writeU16(0)
        writeU16(0)
        writeU16(0) // pb, pe, ph
        writeU32(0L) // teLen

        val w = WireWriter()
        w.u64(1L) // region handle
        w.u16(0) // time dilation
        w.u8(1) // count
        w.u32(0L) // updateFlags
        w.bin2(inner.toByteArray())
        return w.toByteArray()
    }
}
