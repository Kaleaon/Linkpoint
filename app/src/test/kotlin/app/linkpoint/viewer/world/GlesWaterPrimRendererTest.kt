package app.linkpoint.viewer.world

import app.linkpoint.core.env.Env
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrim
import app.linkpoint.core.scene.WaterPrimRender
import app.linkpoint.core.scene.WaterPrimSettings
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesWaterPrimRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin behavioral JVM unit tests for [GlesWaterPrimRenderer]:
 * - full planned surface footprint for triangulated mesh/sculpt water prims,
 * - finite-box surface + four vertical translucent side walls through `PRIM_LIT`,
 * - zero steady-state GPU buffer churn across repeated sync cycles,
 * - per-prim uniform updates (fog colour/density, fresnel, yaw-rotated waves) without rebuilds,
 * - selective UUID rebuilds, removals, and `showWater = false` teardown,
 * - OpenGL ES 2.0 16-bit index limit guarding vs ES 3.0 support,
 * - `collectActiveMeshBuffers`, `resetAfterContextLoss`, and `destroy` handle safety.
 */
class GlesWaterPrimRendererTest {
    private class FakeGpuHarness {
        var nextHandle = 1
        val uploadedFaces = ArrayList<MeshFace>()
        val uploadedPools = ArrayList<NativeBufferPool?>()
        val uploadedEs3Flags = ArrayList<Boolean>()
        val createdBuffers = ArrayList<GlesMeshBuffer>()
        val destroyedBuffers = ArrayList<GlesMeshBuffer>()

        fun upload(face: MeshFace, isEs3: Boolean, pool: NativeBufferPool?): GlesMeshBuffer {
            uploadedFaces += face
            uploadedPools += pool
            uploadedEs3Flags += isEs3
            val id = nextHandle++
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            for (i in 0 until face.vertexCount) {
                val x = face.positions[i * 3]
                val y = face.positions[i * 3 + 1]
                val z = face.positions[i * 3 + 2]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (z < minZ) minZ = z
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
                if (z > maxZ) maxZ = z
            }
            val center =
                if (face.vertexCount > 0) {
                    Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
                } else {
                    Vec3(0f, 0f, 0f)
                }
            val half =
                if (face.vertexCount > 0) {
                    Vec3((maxX - minX) * 0.5f, (maxY - minY) * 0.5f, (maxZ - minZ) * 0.5f)
                } else {
                    Vec3(0f, 0f, 0f)
                }
            val buf = GlesMeshBuffer(
                vbo = id * 10 + 1,
                ibo = id * 10 + 2,
                indexCount = face.indices.size,
                indexType = if (isEs3 && face.vertexCount > 65535) 0x1405 else 0x1403,
                vertexCount = face.vertexCount,
                faceIndex = face.faceIndex,
                isRigged = false,
                boundsCenter = center,
                boundsHalfExtents = half,
                vao = if (isEs3) id * 10 + 3 else 0,
            )
            createdBuffers += buf
            return buf
        }

        fun destroy(buf: GlesMeshBuffer) {
            destroyedBuffers += buf
        }

        fun renderer(pool: NativeBufferPool? = null): GlesWaterPrimRenderer = GlesWaterPrimRenderer(
            scratchPool = pool,
            uploadFace = ::upload,
            destroyBuffer = ::destroy,
        )
    }

    private fun yawQuat(degrees: Float): Quat {
        val half = (degrees * PI / 360.0).toFloat()
        return Quat(0f, 0f, sin(half), cos(half))
    }

    private fun tiltQuat(degrees: Float): Quat {
        val half = (degrees * PI / 360.0).toFloat()
        return Quat(sin(half), 0f, 0f, cos(half))
    }

    private fun textureEntry(r: Float, g: Float, b: Float, a: Float): TextureEntry = TextureEntry(
        default = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(r, g, b, a), 1f, 1f, 0f),
        faces = emptyMap(),
    )

    private fun boxEntry(
        id: UUID,
        pos: Vec3 = Vec3(128f, 128f, 25f),
        rot: Quat = Quat(0f, 0f, 0f, 1f),
        scale: Vec3 = Vec3(10f, 8f, 2f),
        rgba: FloatArray = floatArrayOf(0.15f, 0.45f, 0.72f, 0.65f),
        settings: WaterPrimSettings = WaterPrim.parseDescription(""),
    ): GlesWaterPrimRenderer.Entry {
        val obj = SimObject(
            localId = 100L,
            fullId = id,
            pcode = PCode.PRIM,
            position = pos,
            rotation = rot,
            scale = scale,
            params = PrimParams(),
            textures = textureEntry(rgba[0], rgba[1], rgba[2], rgba[3]),
        )
        val mesh = PrimVolume.build(obj.params)
        val plan = WaterPrimRender.planFor(obj, settings, mesh, Env.DEFAULT_WATER, pos, rot) as WaterPrimRender.Plan.Water
        val geometry = WaterPrimRender.surfaceFootprint(plan, mesh, pos, rot, scale)
        val walls = WaterPrimRender.wallGeometry(plan, mesh, pos, rot, scale)
        return GlesWaterPrimRenderer.Entry(plan, geometry, rot, walls)
    }

    @Test
    fun triangulatedMeshWaterPrimUploadsAllUpwardFacingTrianglesAtPlannedWaterLevel() {
        val harness = FakeGpuHarness()
        val pool = NativeBufferPool()
        val renderer = harness.renderer(pool)

        // 4 upward-facing triangles + 1 side triangle in a single MeshFace (like an LlMesh/Sculpt asset).
        val positions = floatArrayOf(
            // Upward tri 0
            -1f, -1f, 0.5f, 0f, -1f, 0.5f, 0f, 0f, 0.5f,
            // Upward tri 1
            -1f, -1f, 0.5f, 0f, 0f, 0.5f, -1f, 0f, 0.5f,
            // Upward tri 2
            0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f,
            // Upward tri 3
            0f, 0f, 0.5f, 1f, 1f, 0.5f, 0f, 1f, 0.5f,
            // Vertical side tri (normal +X, should be excluded from surface footprint)
            1f, -1f, -0.5f, 1f, 1f, -0.5f, 1f, 1f, 0.5f,
        )
        val normals = floatArrayOf(
            0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f,
            0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f,
            0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f,
            0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f,
            1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f,
        )
        val uvs = FloatArray(15 * 2)
        val indices = IntArray(15) { it }
        val triangulated = PrimMesh(listOf(MeshFace(0, positions, normals, uvs, indices))).triangulated()

        val id = UUID.randomUUID()
        val pos = Vec3(64f, 96f, 30f)
        val rot = Quat(0f, 0f, 0f, 1f)
        val scale = Vec3(4f, 4f, 2f)
        val obj = SimObject(
            localId = 200L,
            fullId = id,
            pcode = PCode.PRIM,
            position = pos,
            rotation = rot,
            scale = scale,
            sculpt = SculptInfo(UUID.randomUUID(), 5),
            textures = textureEntry(0.1f, 0.5f, 0.8f, 0.7f),
        )
        val settings = WaterPrim.parseDescription("")
        val plan = WaterPrimRender.planFor(obj, settings, triangulated, Env.DEFAULT_WATER, pos, rot) as WaterPrimRender.Plan.Water
        val geometry = WaterPrimRender.surfaceFootprint(plan, triangulated, pos, rot, scale)
        val walls = WaterPrimRender.wallGeometry(plan, triangulated, pos, rot, scale)

        renderer.sync(listOf(GlesWaterPrimRenderer.Entry(plan, geometry, rot, walls)), isEs3 = true)

        assertEquals(1, renderer.activeCount)
        assertEquals(1, harness.uploadedFaces.size)
        assertSame(pool, harness.uploadedPools.single())

        val uploadedSurface = harness.uploadedFaces.single()
        // All 4 upward triangles = 12 vertices, NOT a single 3-vertex triangle.
        assertEquals(12, uploadedSurface.vertexCount)
        assertEquals(12, uploadedSurface.indices.size)
        for (i in 0 until uploadedSurface.vertexCount) {
            assertEquals("Footprint vertices live at z=0 before uModel lifts to waterLevel", 0f, uploadedSurface.positions[i * 3 + 2], 1e-5f)
        }

        val cached = renderer.activePrims.single()
        // Local top z = 0.5, scale.z = 2, world pos.z = 30 -> waterLevel = 31.
        assertEquals(31f, cached.waterLevel, 1e-4f)
        assertNull("Mesh water prim should not create finite-box side walls", cached.wall)
    }

    @Test
    fun finiteBoxWaterPrimRendersSurfaceAndFourTranslucentPrimLitSideWalls() {
        val harness = FakeGpuHarness()
        val renderer = harness.renderer()
        val id = UUID.randomUUID()
        val entry = boxEntry(
            id = id,
            rot = yawQuat(35f),
            rgba = floatArrayOf(0.2f, 0.6f, 0.85f, 0.55f),
        )

        renderer.sync(listOf(entry), isEs3 = true)

        assertEquals(1, renderer.activeCount)
        // 1 surface upload + 1 wall upload.
        assertEquals(2, harness.uploadedFaces.size)
        val wallFace = harness.uploadedFaces[1]
        assertEquals("Four vertical side walls = 4 quads = 24 vertices", 24, wallFace.vertexCount)
        assertEquals(24, wallFace.indices.size)
        assertEquals(24 * 3, wallFace.normals.size)
        assertEquals(24 * 2, wallFace.uvs.size)

        val cached = renderer.activePrims.single()
        assertNotNull(cached.wall)

        val drawItems = ArrayList<GlesDrawItem<GlesMeshBuffer>>()
        renderer.collectWallDrawItems(
            whiteTextureId = 77,
            cameraPos = floatArrayOf(120f, 120f, 28f),
            out = drawItems,
        )
        assertEquals(1, drawItems.size)
        val wallItem = drawItems.single()
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(wallItem))
        assertTrue(wallItem.isTransparent)
        assertTrue(wallItem.doubleSided)
        assertEquals(77, wallItem.textureGlId)
        assertEquals(0.2f, wallItem.colorR, 1e-5f)
        assertEquals(0.6f, wallItem.colorG, 1e-5f)
        assertEquals(0.85f, wallItem.colorB, 1e-5f)
        assertEquals(0.55f, wallItem.colorA, 1e-5f)
        assertEquals(1f, wallItem.modelMatrix[0], 1e-5f)
        assertEquals(1f, wallItem.modelMatrix[5], 1e-5f)
        assertEquals(1f, wallItem.modelMatrix[10], 1e-5f)
        assertEquals(1f, wallItem.modelMatrix[15], 1e-5f)
        assertEquals(0f, wallItem.modelMatrix[12], 1e-5f)
        assertEquals(0f, wallItem.modelMatrix[13], 1e-5f)
        assertEquals(0f, wallItem.modelMatrix[14], 1e-5f)
    }

    @Test
    fun staticWaterPrimsTriggerZeroBufferAllocationsOrDestroysAcrossRepeatedSyncs() {
        val harness = FakeGpuHarness()
        val renderer = harness.renderer()
        val id = UUID.randomUUID()

        // Initial sync uploads surface + wall once.
        renderer.sync(listOf(boxEntry(id)), isEs3 = true)
        assertEquals(2, harness.createdBuffers.size)
        assertEquals(0, harness.destroyedBuffers.size)

        val initialSurface = renderer.activePrims.single().surfaceBuffer
        val initialWall = renderer.activePrims.single().wall!!.buffer

        // Simulate 60 seconds of 200ms syncs (300 ticks) with fresh Entry objects at the same transform.
        repeat(300) {
            renderer.sync(listOf(boxEntry(id)), isEs3 = true)
        }

        assertEquals("Zero additional uploads during steady-state viewing", 2, harness.createdBuffers.size)
        assertEquals("Zero buffer destroys during steady-state viewing", 0, harness.destroyedBuffers.size)
        assertSame(initialSurface, renderer.activePrims.single().surfaceBuffer)
        assertSame(initialWall, renderer.activePrims.single().wall!!.buffer)
    }

    @Test
    fun perPrimUniformsUpdateImmediatelyWithoutRebuildingGpuBuffers() {
        val harness = FakeGpuHarness()
        val renderer = harness.renderer()
        val id = UUID.randomUUID()

        // Initial prim with yaw = 0, wave1 = (1, 0), wave2 = (0, 1).
        val initialSettings = WaterPrim.parseDescription("w1,0 v0,1 r0.4,0.2 S1.5 Y1")
        renderer.sync(
            listOf(
                boxEntry(
                    id = id,
                    rot = yawQuat(0f),
                    rgba = floatArrayOf(0.1f, 0.2f, 0.3f, 0.8f),
                    settings = initialSettings,
                ),
            ),
            isEs3 = true,
        )
        assertEquals(2, harness.createdBuffers.size)
        assertEquals(0, harness.destroyedBuffers.size)

        // Update color, wallAlpha, fresnel, wind rotation (+90 deg), timeScale, dynamicWaves=false without moving geometry.
        val updatedSettings = WaterPrim.parseDescription("w1,0 v0,1 r0.75,0.12 O90 W2 S0.5 Y0")
        renderer.sync(
            listOf(
                boxEntry(
                    id = id,
                    rot = yawQuat(0f),
                    rgba = floatArrayOf(0.4f, 0.8f, 0.6f, 0.35f),
                    settings = updatedSettings,
                ),
            ),
            isEs3 = true,
        )

        // Zero GPU buffer churn.
        assertEquals(2, harness.createdBuffers.size)
        assertEquals(0, harness.destroyedBuffers.size)

        val prim = renderer.activePrims.single()
        assertEquals(0.4f, prim.fogColor[0], 1e-5f)
        assertEquals(0.8f, prim.fogColor[1], 1e-5f)
        assertEquals(0.6f, prim.fogColor[2], 1e-5f)
        assertEquals(0.35f, prim.wallAlpha, 1e-5f)
        assertEquals(0.75f, prim.fresnelParams[0], 1e-5f)
        assertEquals(0.12f, prim.fresnelParams[1], 1e-5f)
        // (1, 0) rotated +90 deg and scaled by W=2 -> (0, 2); (0, 1) -> (-2, 0).
        assertEquals(0f, prim.waveDirs[0], 1e-4f)
        assertEquals(2f, prim.waveDirs[1], 1e-4f)
        assertEquals(-2f, prim.waveDirs[2], 1e-4f)
        assertEquals(0f, prim.waveDirs[3], 1e-4f)
        assertEquals(0.5f, prim.timeScale, 1e-5f)
        assertFalse(prim.dynamicWaves)
    }

    @Test
    fun editingOrRemovingOnePrimUpdatesOnlyThatUuid() {
        val harness = FakeGpuHarness()
        val renderer = harness.renderer()
        val idA = UUID.randomUUID()
        val idB = UUID.randomUUID()

        renderer.sync(
            listOf(
                boxEntry(idA, pos = Vec3(100f, 100f, 20f)),
                boxEntry(idB, pos = Vec3(140f, 140f, 22f)),
            ),
            isEs3 = true,
        )
        assertEquals(2, renderer.activeCount)
        assertEquals(4, harness.createdBuffers.size)
        assertEquals(0, harness.destroyedBuffers.size)

        val primAInitial = renderer.activePrims.first { it.objectId == idA }
        val primBInitial = renderer.activePrims.first { it.objectId == idB }
        val oldSurfaceA = primAInitial.surfaceBuffer
        val oldWallA = primAInitial.wall!!.buffer
        val surfaceB = primBInitial.surfaceBuffer
        val wallB = primBInitial.wall!!.buffer

        // Move prim A only.
        renderer.sync(
            listOf(
                boxEntry(idA, pos = Vec3(105f, 100f, 20f)),
                boxEntry(idB, pos = Vec3(140f, 140f, 22f)),
            ),
            isEs3 = true,
        )
        assertEquals(6, harness.createdBuffers.size)
        assertEquals(listOf(oldSurfaceA, oldWallA), harness.destroyedBuffers)
        assertSame(surfaceB, renderer.activePrims.first { it.objectId == idB }.surfaceBuffer)
        assertSame(wallB, renderer.activePrims.first { it.objectId == idB }.wall!!.buffer)

        // Remove prim A; prim B stays untouched.
        val newSurfaceA = renderer.activePrims.first { it.objectId == idA }.surfaceBuffer
        val newWallA = renderer.activePrims.first { it.objectId == idA }.wall!!.buffer
        renderer.sync(listOf(boxEntry(idB, pos = Vec3(140f, 140f, 22f))), isEs3 = true)
        assertEquals(1, renderer.activeCount)
        assertTrue(harness.destroyedBuffers.contains(newSurfaceA))
        assertTrue(harness.destroyedBuffers.contains(newWallA))
        assertFalse(harness.destroyedBuffers.contains(surfaceB))
        assertFalse(harness.destroyedBuffers.contains(wallB))

        // Tilt prim B so it is no longer a finite box -> wall destroyed.
        renderer.sync(listOf(boxEntry(idB, pos = Vec3(140f, 140f, 22f), rot = tiltQuat(20f))), isEs3 = true)
        assertNull(renderer.activePrims.single().wall)
        assertTrue(harness.destroyedBuffers.contains(wallB))

        // Disabling showWater / isolating prim -> sync empty list destroys remaining surface.
        val tiltedSurfaceB = renderer.activePrims.single().surfaceBuffer
        renderer.sync(emptyList(), isEs3 = true)
        assertEquals(0, renderer.activeCount)
        assertTrue(harness.destroyedBuffers.contains(tiltedSurfaceB))
    }

    @Test
    fun es2SkipsSurfacesExceeding16BitIndexLimitWhileEs3AcceptsThem() {
        val harness = FakeGpuHarness()
        val renderer = harness.renderer()
        val id = UUID.randomUUID()
        val oversizedCount = GlesWaterPrimRenderer.MAX_ES2_VERTICES + 1
        val hugeGeometry = WaterPrimRender.SurfaceGeometry(
            positions = FloatArray(oversizedCount * 3),
            indexCount = oversizedCount,
        )
        val plan = WaterPrimRender.Plan.Water(
            objectId = id,
            surfaceFaceIndices = listOf(0),
            waterLevel = 20f,
            params = WaterPrimRender.resolveParams(WaterPrim.parseDescription(""), Env.DEFAULT_WATER, null),
            isFiniteBox = false,
            boxBounds = null,
            isFlexible = false,
        )
        val entry = GlesWaterPrimRenderer.Entry(
            plan = plan,
            geometry = hugeGeometry,
            rotation = Quat(0f, 0f, 0f, 1f),
            walls = WaterPrimRender.WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0),
        )

        // ES 2.0 skips > 65,535 vertices.
        renderer.sync(listOf(entry), isEs3 = false)
        assertEquals(0, renderer.activeCount)
        assertEquals(0, harness.createdBuffers.size)

        // ES 3.0 accepts > 65,535 vertices (uses GL_UNSIGNED_INT).
        renderer.sync(listOf(entry), isEs3 = true)
        assertEquals(1, renderer.activeCount)
        assertEquals(1, harness.createdBuffers.size)
        assertEquals(0, harness.destroyedBuffers.size)
    }

    @Test
    fun collectActiveBuffersContextLossAndDestroyRespectGlContextLifecycle() {
        val harness = FakeGpuHarness()
        val renderer = harness.renderer()
        val id = UUID.randomUUID()

        renderer.sync(listOf(boxEntry(id)), isEs3 = true)
        val surfaceBuf = renderer.activePrims.single().surfaceBuffer
        val wallBuf = renderer.activePrims.single().wall!!.buffer

        val active: MutableSet<GlesMeshBuffer> = Collections.newSetFromMap(IdentityHashMap())
        renderer.collectActiveMeshBuffers(active)
        assertEquals(2, active.size)
        assertTrue(active.contains(surfaceBuf))
        assertTrue(active.contains(wallBuf))

        // Context loss must clear handles WITHOUT invoking glDeleteBuffers / destroyBuffer.
        renderer.resetAfterContextLoss()
        assertEquals(0, renderer.activeCount)
        assertEquals(0, harness.destroyedBuffers.size)

        // After recovery, re-sync creates fresh buffers and destroy() frees both surface and wall.
        renderer.sync(listOf(boxEntry(id)), isEs3 = true)
        val recoveredSurface = renderer.activePrims.single().surfaceBuffer
        val recoveredWall = renderer.activePrims.single().wall!!.buffer
        renderer.destroy()
        assertEquals(0, renderer.activeCount)
        assertEquals(2, harness.destroyedBuffers.size)
        assertTrue(harness.destroyedBuffers.contains(recoveredSurface))
        assertTrue(harness.destroyedBuffers.contains(recoveredWall))
    }
}
