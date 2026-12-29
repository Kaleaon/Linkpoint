package app.linkpoint.viewer.world.shared

import app.linkpoint.core.scene.FoliageMeshGenerator
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldPicker
import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.TerrainPatch
import app.linkpoint.viewer.ui.objectGeometryKindLabel
import app.linkpoint.viewer.world.StaticInstanceBatchKey
import app.linkpoint.viewer.world.StaticInstancingPolicy
import app.linkpoint.viewer.world.computeWorldObjectSignature
import app.linkpoint.viewer.world.gles.computeGlesObjectSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class FoliageRenderingAndPickingTest {

    @Test
    fun `SharedWorldPickingSupport returns cached foliage faces and WorldPicker hits trees and grass`() {
        val scene = SceneStore()
        val pool = SharedRenderResourcePool()
        val pickingSupport = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1f },
            peekMesh = { _, _ -> null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
        )

        val oak = SimObject(
            localId = 701L,
            fullId = UUID(0L, 701L),
            pcode = PCode.TREE,
            treeSpecies = 1,
            position = Vec3(15f, 0f, 10f),
            scale = Vec3(4f, 4f, 8f),
        )
        val grass = SimObject(
            localId = 702L,
            fullId = UUID(0L, 702L),
            pcode = PCode.GRASS,
            treeSpecies = 3,
            position = Vec3(25f, 0f, 10f),
            scale = Vec3(4f, 4f, 2f),
        )
        scene.putForTest(oak)
        scene.putForTest(grass)

        val oakFaces1 = pickingSupport.cpuFacesForPick(oak, distance = 10f)
        val oakFaces2 = pickingSupport.cpuFacesForPick(oak, distance = 10f)
        assertNotNull(oakFaces1)
        assertEquals(2, oakFaces1!!.size)
        assertEquals(oakFaces1, oakFaces2)
        assertTrue("Shared pool should record geometry cache hit for repeated foliage lookup", pool.stats().geometryHits >= 1L)

        val treeHit = WorldPicker.pick(
            ray = Ray3(Vec3(15f, -10f, 10f), Vec3(0f, 1f, 0f)),
            scene = scene,
            geometryProvider = pickingSupport::cpuFacesForPick,
        )
        assertNotNull(treeHit)
        assertEquals(701L, treeHit!!.obj.localId)

        val grassHit = WorldPicker.pick(
            ray = Ray3(Vec3(25f, -10f, 9.7f), Vec3(0f, 1f, 0f)),
            scene = scene,
            geometryProvider = pickingSupport::cpuFacesForPick,
        )
        assertNotNull(grassHit)
        assertEquals(702L, grassHit!!.obj.localId)
    }

    @Test
    fun `StaticInstancingPolicy batches identical foliage species and LOD tiers with prim_lit_mask`() {
        val pineA = SimObject(localId = 801L, pcode = PCode.TREE, treeSpecies = 0, position = Vec3(5f, 5f, 20f), scale = Vec3(4f, 4f, 8f))
        val pineB = SimObject(localId = 802L, pcode = PCode.TREE, treeSpecies = 0, position = Vec3(12f, 8f, 20f), scale = Vec3(5f, 5f, 9f))
        val oak = SimObject(localId = 803L, pcode = PCode.NEW_TREE, treeSpecies = 1, position = Vec3(20f, 5f, 20f), scale = Vec3(4f, 4f, 8f))
        val grass = SimObject(localId = 804L, pcode = PCode.GRASS, treeSpecies = 0, position = Vec3(24f, 5f, 20f), scale = Vec3(3f, 3f, 1f))

        for (obj in listOf(pineA, pineB, oak, grass)) {
            assertTrue(
                "Foliage object ${obj.localId} should be eligible for static instancing",
                StaticInstancingPolicy.isEligibleForStaticInstancing(
                    o = obj,
                    hasOwnerAvatar = false,
                    hasAttachRoot = false,
                    isWaterHidden = false,
                ),
            )
        }

        // Trunk uses prim_lit and foliage cards use prim_lit_mask: both qualify for static instancing.
        assertTrue(StaticInstancingPolicy.areShaderPathsEligibleForStaticInstancing(arrayOf("prim_lit", "prim_lit_mask")))
        assertTrue(StaticInstancingPolicy.areShaderPathsEligibleForStaticInstancing(arrayOf("prim_lit_mask")))

        val pineKey = StaticInstanceBatchKey(
            geometryKey = SharedGeometryKey.Foliage(PCode.TREE, species = 0, detailTier = 2, mirrorMask = 0),
            materialSignature = 42,
            castShadows = true,
        )
        val oakKey = StaticInstanceBatchKey(
            geometryKey = SharedGeometryKey.Foliage(PCode.NEW_TREE, species = 1, detailTier = 2, mirrorMask = 0),
            materialSignature = 43,
            castShadows = true,
        )
        val (batches, unbatched) = StaticInstancingPolicy.partitionBatches(
            candidates = listOf(pineKey to pineA, pineKey to pineB, oakKey to oak),
            localIdOf = { it.localId },
        )
        assertEquals("Two identical pines should form one instanced batch", 1, batches.size)
        assertEquals(listOf(801L, 802L), batches.single().second.map { it.localId })
        assertEquals("Single oak should remain unbatched", listOf(803L), unbatched.map { it.localId })
    }

    @Test
    fun `WorldActionSheet labels trees and grass accurately and signatures distinguish species`() {
        val tree = SimObject(localId = 901L, pcode = PCode.TREE, treeSpecies = 0)
        val newTree = SimObject(localId = 902L, pcode = PCode.NEW_TREE, treeSpecies = 1)
        val grass = SimObject(localId = 903L, pcode = PCode.GRASS, treeSpecies = 2)

        assertEquals("Tree", objectGeometryKindLabel(tree))
        assertEquals("Tree", objectGeometryKindLabel(newTree))
        assertEquals("Grass", objectGeometryKindLabel(grass))

        assertTrue(FoliageMeshGenerator.isFoliageCardFace(PCode.TREE, FoliageMeshGenerator.FACE_FOLIAGE))
        assertTrue(FoliageMeshGenerator.isFoliageCardFace(PCode.GRASS, FoliageMeshGenerator.FACE_GRASS))

        val sigPine = computeWorldObjectSignature(tree, meshLod = "medium_lod")
        val sigOak = computeWorldObjectSignature(tree.copy(treeSpecies = 1), meshLod = "medium_lod")
        assertNotEquals("Filament signature must differentiate tree species", sigPine, sigOak)

        val glesSigPine = computeGlesObjectSignature(tree, lod = "medium_lod", ownerKey = 0L)
        val glesSigOak = computeGlesObjectSignature(tree.copy(treeSpecies = 1), lod = "medium_lod", ownerKey = 0L)
        assertNotEquals("GLES signature must differentiate tree species", glesSigPine, glesSigOak)
    }

    @Test
    fun `SharedWorldPickingSupport and WorldPicker foliageFaces build terrain-conformed grass and hit on sloped terrain`() {
        // Sloped terrain patch covering x=[32..47], y=[32..47]: rises +0.2m per meter along +X.
        // At x=36: height=21.0m. At x=40: height=21.8m.
        val heightmap = Heightmap()
        val slopedHeights = FloatArray(16 * 16) { idx ->
            val localX = idx % 16
            val worldX = 32 + localX
            21.0f + (worldX - 36) * 0.2f
        }
        heightmap.put(TerrainPatch(2, 2, slopedHeights))

        val grass = SimObject(
            localId = 950L,
            fullId = UUID(0L, 950L),
            pcode = PCode.GRASS,
            treeSpecies = 0,
            position = Vec3(36f, 36f, 20f),
            rotation = Quat(0f, 0f, 0f, 1f),
            scale = Vec3(4f, 4f, 4f),
        )
        val scene = SceneStore()
        scene.putForTest(grass)

        val pool = SharedRenderResourcePool()
        val conformedSupport = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = pool,
            lodFactorProvider = { 1f },
            peekMesh = { _, _ -> null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
            heightmapProvider = { heightmap },
        )
        val flatSupport = SharedWorldPickingSupport(
            scene = scene,
            sharedPool = SharedRenderResourcePool(),
            lodFactorProvider = { 1f },
            peekMesh = { _, _ -> null },
            requestMesh = {},
            requestSculpt = { false },
            peekSculpt = { null },
        )

        val flatFaces = flatSupport.cpuFacesForPick(grass, distance = 10f)
        val conformedFaces = conformedSupport.cpuFacesForPick(grass, distance = 10f)
        assertNotNull(flatFaces)
        assertNotNull(conformedFaces)
        assertEquals("Flat grass base should rest at local -0.5", -0.5f, minLocalZ(flatFaces!!), 1e-4f)
        assertTrue(
            "Terrain-conformed grass should sit higher than flat fallback on elevated sloped terrain",
            minLocalZ(conformedFaces!!) > 0f,
        )

        // WorldPicker.foliageFaces must also conform to the supplied heightmap and distinct cache keys.
        val pickerFlatFaces = WorldPicker.foliageFaces(grass, detailTier = 2, heightmap = null)
        val pickerConformedFaces = WorldPicker.foliageFaces(grass, detailTier = 2, heightmap = heightmap)
        assertEquals(-0.5f, minLocalZ(pickerFlatFaces), 1e-4f)
        assertTrue(minLocalZ(pickerConformedFaces) > 0f)

        // A horizontal ray at z=21.2m passes right through the sloped terrain-conformed center cluster
        // (base at 21.0m, height ~1.5m), while flat grass starts at 18.0m and ends below 21.2m.
        val slopedRay = Ray3(Vec3(36f, 26f, 21.2f), Vec3(0f, 1f, 0f))
        val flatMiss = WorldPicker.pick(
            ray = slopedRay,
            scene = scene,
            geometryProvider = flatSupport::cpuFacesForPick,
        )
        assertNull("Flat grass without heightmap should not be hit at elevated sloped terrain height", flatMiss)

        val conformedHit = WorldPicker.pick(
            ray = slopedRay,
            scene = scene,
            geometryProvider = conformedSupport::cpuFacesForPick,
        )
        assertNotNull("Terrain-conformed picking support should hit grass on sloped terrain", conformedHit)
        assertEquals(950L, conformedHit!!.obj.localId)

        val pickerHit = WorldPicker.pick(
            ray = slopedRay,
            scene = scene,
            geometryProvider = { obj, _ -> WorldPicker.foliageFaces(obj, detailTier = 2, heightmap = heightmap) },
        )
        assertNotNull("WorldPicker.foliageFaces with heightmap should hit grass on sloped terrain", pickerHit)
        assertEquals(950L, pickerHit!!.obj.localId)

        // Moving the grass higher up the slope must produce a new cache key and updated vertex Z values.
        val movedGrass = grass.copy(position = Vec3(40f, 36f, 20f))
        val movedFaces = conformedSupport.cpuFacesForPick(movedGrass, distance = 10f)
        assertNotNull(movedFaces)
        assertTrue(
            "Moved grass up-slope should have higher minimum local Z than original position",
            minLocalZ(movedFaces!!) > minLocalZ(conformedFaces),
        )
    }

    private fun minLocalZ(faces: List<MeshFace>): Float {
        var minVal = Float.POSITIVE_INFINITY
        for (face in faces) {
            for (i in 0 until face.vertexCount) {
                val z = face.positions[i * 3 + 2]
                if (z < minVal) minVal = z
            }
        }
        return minVal
    }
}
