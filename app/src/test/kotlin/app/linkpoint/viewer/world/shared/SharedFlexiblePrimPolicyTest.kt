package app.linkpoint.viewer.world.shared

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.FilamentFlexiStepper
import app.linkpoint.viewer.world.Geometry
import app.linkpoint.viewer.world.GraphicsPreset
import app.linkpoint.viewer.world.ThermalPressure
import app.linkpoint.viewer.world.gles.GlesDrawnObject
import app.linkpoint.viewer.world.gles.GlesGeometryBuilder
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class SharedFlexiblePrimPolicyTest {

    /** Camera at (0, 0, 0) looking down +X with 60° vertical FOV and 16:9 aspect. */
    private fun forwardLookingFrustum(): FrustumCuller = FrustumCuller.fromCamera(
        pose = CameraPose(
            eye = Vec3(0f, 0f, 0f),
            center = Vec3(10f, 0f, 0f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        ),
        aspect = 16f / 9f,
        near = 0.1f,
        far = 256f,
    )

    private fun makeFlexPrim(
        localId: Long,
        pos: Vec3,
        scale: Vec3 = Vec3(1f, 1f, 1f),
        flex: FlexibleParams = FlexibleParams(
            softness = 2,
            gravity = 0.5f,
            drag = 1.5f,
            wind = 1.5f,
            tension = 1.0f,
            force = Vec3(0.2f, 0.1f, 0f),
        ),
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0x3000L, localId),
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = scale,
        params = PrimParams(),
        flexible = flex,
    )

    private fun makeGlesFlexDrawn(
        obj: SimObject,
        faces: List<MeshFace>,
    ): GlesDrawnObject {
        val buffers = faces.map { f ->
            GlesMeshBuffer(
                vbo = f.faceIndex + 1,
                ibo = f.faceIndex + 101,
                indexCount = f.indices.size,
                indexType = 0x1403,
                vertexCount = f.vertexCount,
                faceIndex = f.faceIndex,
                isRigged = false,
                boundsCenter = Vec3.ZERO,
                boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
            )
        }
        return GlesDrawnObject(
            localId = obj.localId,
            signature = 1,
            faces = buffers,
            apps = List(buffers.size) { null },
            baseFlexMesh = faces,
        ).apply {
            worldCenterPos = obj.position
            appliedScale = obj.scale
            worldHalfExtents = Vec3(obj.scale.x * 0.5f, obj.scale.y * 0.5f, obj.scale.z * 0.5f)
        }
    }

    @Test
    fun `distance cutoff enforces 48m cap matching AVATAR_SKIN_DISTANCE`() {
        val flex = FlexibleParams()
        val half = Vec3(0.5f, 0.5f, 0.5f)
        val scale = Vec3(1f, 1f, 1f)

        assertTrue(
            "Prim at 47.9m must update",
            SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                localId = 1L,
                worldCenterPos = Vec3(47.9f, 0f, 0f),
                worldHalfExtents = half,
                scale = scale,
                flex = flex,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                frustumCuller = null,
                frameIndex = 0L,
                stepDivisor = 1,
            ),
        )
        assertTrue(
            "Prim at exact 48.0m boundary must update",
            SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                localId = 1L,
                worldCenterPos = Vec3(48.0f, 0f, 0f),
                worldHalfExtents = half,
                scale = scale,
                flex = flex,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                frustumCuller = null,
                frameIndex = 0L,
                stepDivisor = 1,
            ),
        )
        assertFalse(
            "Prim beyond 48.0m must be culled",
            SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                localId = 1L,
                worldCenterPos = Vec3(48.05f, 0f, 0f),
                worldHalfExtents = half,
                scale = scale,
                flex = flex,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                frustumCuller = null,
                frameIndex = 0L,
                stepDivisor = 1,
            ),
        )
    }

    @Test
    fun `frustum culling respects 8m near-camera guard and bend-expanded radius`() {
        val culler = forwardLookingFrustum()
        val flex = FlexibleParams(softness = 3, gravity = 1.0f, drag = 1.0f, wind = 3.0f, tension = 0.5f)
        val half = Vec3(0.5f, 0.5f, 0.5f)
        val scale = Vec3(1f, 1f, 1f)

        // Behind camera at 5m (inside 8m near-camera guard): must NOT be frustum-culled.
        assertTrue(
            "Prim inside 8m near-camera guard must bypass frustum rejection",
            SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                localId = 10L,
                worldCenterPos = Vec3(-5f, 0f, 0f),
                worldHalfExtents = half,
                scale = scale,
                flex = flex,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                frustumCuller = culler,
                frameIndex = 0L,
                stepDivisor = 1,
            ),
        )

        // Behind camera at 12m (outside 8m near-camera guard): must be frustum-culled.
        assertFalse(
            "Prim behind camera beyond 8m guard must be frustum-culled",
            SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                localId = 11L,
                worldCenterPos = Vec3(-12f, 0f, 0f),
                worldHalfExtents = half,
                scale = scale,
                flex = flex,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                frustumCuller = culler,
                frameIndex = 0L,
                stepDivisor = 1,
            ),
        )

        // Expanded bounding radius must strictly exceed base rest radius when flexible bend is non-zero.
        val baseRadius = half.length()
        val expandedRadius = SharedFlexiblePrimPolicy.expandedBoundingRadius(half, scale, flex)
        assertTrue("Expanded radius ($expandedRadius) must exceed base radius ($baseRadius)", expandedRadius > baseRadius + 0.5f)

        // Place a prim just outside the frustum for baseRadius but inside for expandedRadius.
        val topPlaneZAt10m = 10f * kotlin.math.tan(Math.toRadians(30.0)).toFloat()
        val nearEdgePos = Vec3(10f, 0f, topPlaneZAt10m + baseRadius + 0.5f)
        assertFalse("Base rest sphere should lie outside frustum", culler.intersectsSphere(nearEdgePos, baseRadius))
        assertTrue("Bend-expanded sphere must intersect frustum", culler.intersectsSphere(nearEdgePos, expandedRadius))
        assertTrue(
            "Prim bending into view must pass frustum check",
            SharedFlexiblePrimPolicy.shouldUpdateFlexiPrim(
                localId = 12L,
                worldCenterPos = nearEdgePos,
                worldHalfExtents = half,
                scale = scale,
                flex = flex,
                camX = 0f,
                camY = 0f,
                camZ = 0f,
                frustumCuller = culler,
                frameIndex = 0L,
                stepDivisor = 1,
            ),
        )
    }

    @Test
    fun `staggered cadence scales across FULL BALANCED CONSERVE and Battery Saver evenly`() {
        val govFull = AdaptiveFrameGovernor().currentSnapshot
        val govBalanced = AdaptiveFrameGovernor(stepDownThresholdFrames = 2).recordFrameTimeNanos(
            frameDurationNanos = 8_000_000L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.ELEVATED,
        )
        val govConserve = AdaptiveFrameGovernor(stepDownThresholdFrames = 2).recordFrameTimeNanos(
            frameDurationNanos = 8_000_000L,
            targetFps = 60f,
            batterySaverEnabled = false,
            thermalPressure = ThermalPressure.THROTTLING,
        )

        val fullBudget = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.STANDARD,
            drawDistanceMeters = 128f,
            governorBudget = govFull,
        )
        val balancedBudget = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.STANDARD,
            drawDistanceMeters = 128f,
            governorBudget = govBalanced,
        )
        val conserveBudget = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.STANDARD,
            drawDistanceMeters = 128f,
            governorBudget = govConserve,
        )
        val batterySaverBudget = SharedEffectsBudgetResolver.resolve(
            preset = GraphicsPreset.HIGH,
            deviceTier = DeviceTier.STANDARD,
            drawDistanceMeters = 128f,
            governorBudget = govFull,
            batterySaverEnabled = true,
        )

        assertEquals(1, fullBudget.flexiStepDivisor)
        assertEquals(2, balancedBudget.flexiStepDivisor)
        assertEquals(3, conserveBudget.flexiStepDivisor)
        assertEquals(4, batterySaverBudget.flexiStepDivisor)
        assertEquals(48f, fullBudget.maxFlexiDistanceMeters, 1e-6f)

        // Verify deterministic even slot staggering over 120 prims across each divisor.
        val primIds = (1L..120L).toList()
        for (divisor in listOf(1, 2, 3, 4)) {
            val perObjectHits = HashMap<Long, Int>()
            for (frame in 0L until divisor.toLong()) {
                var frameHits = 0
                for (id in primIds) {
                    if (SharedFlexiblePrimPolicy.shouldStepOnFrame(id, frame, divisor)) {
                        frameHits++
                        perObjectHits[id] = (perObjectHits[id] ?: 0) + 1
                    }
                }
                assertEquals("Each frame must process 1/$divisor of objects", 120 / divisor, frameHits)
            }
            for (id in primIds) {
                assertEquals("Every object must update exactly once per $divisor-frame cycle", 1, perObjectHits[id])
            }
        }
    }

    @Test
    fun `allocation-free vertex packers match legacy MeshFace packers identically`() {
        val face = PrimVolume.build(PrimParams()).faces.first()
        val flex = FlexibleParams(softness = 2, gravity = 0.8f, drag = 1.2f, wind = 2.0f, tension = 1.0f)
        val deformed = flex.deformFace(face, 1.35f)

        // Filament Geometry.packDynamicVerticesInto
        val legacyFilBuf = ByteBuffer.allocateDirect(face.vertexCount * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val (legacyCenter, legacyHalf) = Geometry.packDynamicVerticesInto(deformed, legacyFilBuf)

        val scratch = FlexiScratchBuffers()
        scratch.ensureCapacity(face.vertexCount)
        val written = flex.deformFaceInto(face, 1.35f, scratch.positions, scratch.normals)
        val newFilBuf = ByteBuffer.allocateDirect(face.vertexCount * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        Geometry.packDynamicVerticesInto(
            written,
            scratch.positions,
            scratch.normals,
            face.uvs,
            face.indices,
            newFilBuf,
            scratch.boundsMinMax,
            scratch.tangents,
            scratch.bitangents,
        )

        assertEquals(legacyFilBuf.remaining(), newFilBuf.remaining())
        for (i in 0 until legacyFilBuf.remaining()) {
            assertEquals("Filament packed byte mismatch at $i", legacyFilBuf.get(i), newFilBuf.get(i))
        }
        assertEquals(legacyCenter[0], (scratch.boundsMinMax[0] + scratch.boundsMinMax[3]) / 2f, 1e-6f)
        assertEquals(legacyCenter[1], (scratch.boundsMinMax[1] + scratch.boundsMinMax[4]) / 2f, 1e-6f)
        assertEquals(legacyCenter[2], (scratch.boundsMinMax[2] + scratch.boundsMinMax[5]) / 2f, 1e-6f)
        assertEquals(legacyHalf[0], ((scratch.boundsMinMax[3] - scratch.boundsMinMax[0]) / 2f).coerceAtLeast(1e-4f), 1e-6f)
        assertEquals(legacyHalf[1], ((scratch.boundsMinMax[4] - scratch.boundsMinMax[1]) / 2f).coerceAtLeast(1e-4f), 1e-6f)
        assertEquals(legacyHalf[2], ((scratch.boundsMinMax[5] - scratch.boundsMinMax[2]) / 2f).coerceAtLeast(1e-4f), 1e-6f)

        // GLES GlesGeometryBuilder.packStaticVerticesInto
        val legacyGlesBuf = ByteBuffer.allocateDirect(face.vertexCount * GlesGeometryBuilder.STATIC_STRIDE).order(ByteOrder.nativeOrder())
        val (glesCenter, glesHalf) = GlesGeometryBuilder.packStaticVerticesInto(deformed, legacyGlesBuf)

        val newGlesBuf = ByteBuffer.allocateDirect(face.vertexCount * GlesGeometryBuilder.STATIC_STRIDE).order(ByteOrder.nativeOrder())
        GlesGeometryBuilder.packStaticVerticesInto(written, scratch.positions, scratch.normals, face.uvs, newGlesBuf, scratch.boundsMinMax)

        assertEquals(legacyGlesBuf.remaining(), newGlesBuf.remaining())
        for (i in 0 until legacyGlesBuf.remaining()) {
            assertEquals("GLES packed byte mismatch at $i", legacyGlesBuf.get(i), newGlesBuf.get(i))
        }
        assertEquals(glesCenter.x, (scratch.boundsMinMax[0] + scratch.boundsMinMax[3]) * 0.5f, 1e-6f)
        assertEquals(glesCenter.y, (scratch.boundsMinMax[1] + scratch.boundsMinMax[4]) * 0.5f, 1e-6f)
        assertEquals(glesCenter.z, (scratch.boundsMinMax[2] + scratch.boundsMinMax[5]) * 0.5f, 1e-6f)
        assertEquals(glesHalf.x, ((scratch.boundsMinMax[3] - scratch.boundsMinMax[0]) * 0.5f).coerceAtLeast(1e-4f), 1e-6f)
        assertEquals(glesHalf.y, ((scratch.boundsMinMax[4] - scratch.boundsMinMax[1]) * 0.5f).coerceAtLeast(1e-4f), 1e-6f)
        assertEquals(glesHalf.z, ((scratch.boundsMinMax[5] - scratch.boundsMinMax[2]) * 0.5f).coerceAtLeast(1e-4f), 1e-6f)
    }

    @Test
    fun `FilamentFlexiStepper and GlesDynamicGeometryStepper skip distant and off-screen prims`() {
        val baseFaces = PrimVolume.build(PrimParams()).faces
        val scene = SceneStore()
        val camPos = floatArrayOf(0f, 0f, 0f)
        val culler = forwardLookingFrustum()

        val nearVisible = makeFlexPrim(localId = 1L, pos = Vec3(15f, 0f, 0f))
        val nearGuardBehind = makeFlexPrim(localId = 2L, pos = Vec3(-5f, 0f, 0f))
        val offscreenFarFromGuard = makeFlexPrim(localId = 3L, pos = Vec3(-15f, 0f, 0f))
        val beyond48m = makeFlexPrim(localId = 4L, pos = Vec3(55f, 0f, 0f))

        listOf(nearVisible, nearGuardBehind, offscreenFarFromGuard, beyond48m).forEach { scene.putForTest(it) }

        // 1. Test FilamentFlexiStepper
        data class FakeFilamentDrawn(
            val localId: Long,
            val baseFlexMesh: List<MeshFace>,
            val faces: List<Int>,
            val worldCenterPos: Vec3,
            val worldHalfExtents: Vec3,
            val scale: Vec3,
        )

        val filamentDrawn = listOf(nearVisible, nearGuardBehind, offscreenFarFromGuard, beyond48m).associate { o ->
            o.localId to FakeFilamentDrawn(
                localId = o.localId,
                baseFlexMesh = baseFaces,
                faces = baseFaces.indices.toList(),
                worldCenterPos = o.position,
                worldHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
                scale = o.scale,
            )
        }
        val filamentUploadedObjects = ArrayList<Long>()
        var filamentFaceUploads = 0
        val filamentScratch = FlexiScratchBuffers()

        val updatedFilamentCount = FilamentFlexiStepper.step(
            flexDrawnIds = filamentDrawn.keys,
            drawn = filamentDrawn,
            scene = scene,
            elapsedSeconds = 1.25f,
            camPos = camPos,
            frustumCuller = culler,
            frameIndex = 0L,
            stepDivisor = 1,
            scratch = filamentScratch,
            baseFlexMeshOf = { it.baseFlexMesh },
            facesOf = { it.faces },
            worldCenterPosOf = { it.worldCenterPos },
            worldHalfExtentsOf = { it.worldHalfExtents },
            scaleOf = { it.scale },
            updateFaceVertices = { _, n, pos, _, _, _, bounds ->
                filamentFaceUploads++
                var minX = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE
                for (v in 0 until n) {
                    val x = pos[v * 3]
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
                bounds[0] = minX
                bounds[1] = -0.5f
                bounds[2] = -0.5f
                bounds[3] = maxX
                bounds[4] = 0.5f
                bounds[5] = 0.5f
                true
            },
            onObjectBoundsUpdated = { d, _, _, _, _, _, _ ->
                filamentUploadedObjects += d.localId
            },
        )

        assertEquals("Only near visible and 8m near-guard prims may update", 2, updatedFilamentCount)
        assertEquals(setOf(1L, 2L), filamentUploadedObjects.toSet())
        assertEquals(2 * baseFaces.size, filamentFaceUploads)
        assertFalse("Off-screen prim beyond 8m must not upload", 3L in filamentUploadedObjects)
        assertFalse("Distant prim beyond 48m must not upload", 4L in filamentUploadedObjects)

        // 2. Test GlesDynamicGeometryStepper
        val glesDrawn = listOf(nearVisible, nearGuardBehind, offscreenFarFromGuard, beyond48m).associate { o ->
            o.localId to makeGlesFlexDrawn(o, baseFaces)
        }
        val glesUploadedFaceBuffers = ArrayList<GlesMeshBuffer>()
        var legacyUploads = 0
        val glesScratch = FlexiScratchBuffers()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)

        val invalidated = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = glesDrawn,
            animatedDrawnIds = emptySet(),
            flexDrawnIds = glesDrawn.keys,
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            elapsedSeconds = 1.25f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { _, _, _, _ -> false },
            updateStaticVertices = { _, _ -> legacyUploads++ },
            camPos = camPos,
            frustumCuller = culler,
            frameIndex = 0L,
            flexiStepDivisor = 1,
            maxFlexiDistance = SharedFlexiblePrimPolicy.MAX_FLEXI_DISTANCE_METERS,
            flexiScratch = glesScratch,
            updateStaticVerticesRaw = { buf, _, _, _, _, _ ->
                glesUploadedFaceBuffers += buf
            },
        )

        assertFalse(invalidated)
        assertEquals("Allocation-free path must not invoke legacy MeshFace upload callback", 0, legacyUploads)
        assertEquals(
            "GLES stepper must upload only the 2 visible/near-guard prims",
            2 * baseFaces.size,
            glesUploadedFaceBuffers.size,
        )
        val culledBuffers = (glesDrawn[3L]!!.faces + glesDrawn[4L]!!.faces).toSet()
        assertTrue(
            "Distant and off-screen GLES flexi prims must issue zero vertex uploads",
            glesUploadedFaceBuffers.none { it in culledBuffers },
        )
    }

    @Test
    fun `before and after JVM benchmark over 500 flexible prims confirms near-zero allocations and CPU reduction`() {
        val baseFaces = PrimVolume.build(PrimParams()).faces
        val scene = SceneStore()
        val camPos = floatArrayOf(0f, 0f, 0f)
        val culler = forwardLookingFrustum()

        // 500 flexible prims: 100 nearby visible (10..40m in front), 200 off-screen (behind camera at 15..35m),
        // 200 distant (55..110m in front).
        val prims = ArrayList<SimObject>(500)
        for (i in 0 until 500) {
            val pos = when {
                i < 100 -> Vec3(10f + (i % 30), ((i % 7) - 3) * 1.2f, 0f)
                i < 300 -> Vec3(-(15f + (i % 20)), ((i % 9) - 4) * 2f, 0f)
                else -> Vec3(55f + (i % 55), ((i % 7) - 3) * 2f, 0f)
            }
            val obj = makeFlexPrim(localId = (i + 1).toLong(), pos = pos)
            prims += obj
            scene.putForTest(obj)
        }

        val maxVerts = baseFaces.maxOf { it.vertexCount }
        val packBuf = ByteBuffer.allocateDirect(maxVerts * Geometry.STRIDE).order(ByteOrder.nativeOrder())
        val scratch = FlexiScratchBuffers()
        scratch.ensureCapacity(maxVerts)

        val drawnMap = prims.associate { o -> o.localId to o }
        val ids = drawnMap.keys
        val unitHalfExtents = Vec3(0.5f, 0.5f, 0.5f)

        var legacyFaceOps = 0
        fun runLegacyFrame(t: Float): Int {
            var checksum = 0
            for (localId in ids) {
                val o = scene.get(localId) ?: continue
                val flex = o.flexible ?: continue
                for (face in baseFaces) {
                    val deformed = flex.deformFace(face, t)
                    val (c, _) = Geometry.packDynamicVerticesInto(deformed, packBuf)
                    checksum += c[0].toRawBits()
                    legacyFaceOps++
                }
            }
            return checksum
        }

        var optFaceOps = 0
        fun runOptimizedFrame(frameIdx: Long, t: Float, divisor: Int): Int {
            var checksum = 0
            val _ = FilamentFlexiStepper.step(
                flexDrawnIds = ids,
                drawn = drawnMap,
                scene = scene,
                elapsedSeconds = t,
                camPos = camPos,
                frustumCuller = culler,
                frameIndex = frameIdx,
                stepDivisor = divisor,
                scratch = scratch,
                baseFlexMeshOf = { baseFaces },
                facesOf = { baseFaces },
                worldCenterPosOf = { it.position },
                worldHalfExtentsOf = { unitHalfExtents },
                scaleOf = { it.scale },
                updateFaceVertices = { _, n, pos, nrm, uvs, indices, bounds ->
                    Geometry.packDynamicVerticesInto(n, pos, nrm, uvs, indices, packBuf, bounds, scratch.tangents, scratch.bitangents)
                    checksum += bounds[0].toRawBits()
                    optFaceOps++
                    true
                },
                onObjectBoundsUpdated = { _, minX, _, _, _, _, _ ->
                    checksum += minX.toRawBits()
                },
            )
            return checksum
        }

        // Warm up all three paths (legacy, FULL, and BALANCED) before measurement.
        var sink = 0
        for (f in 0 until 20) {
            sink = sink xor runLegacyFrame(f * 0.016f)
            sink = sink xor runOptimizedFrame(f.toLong(), f * 0.016f, divisor = 1)
            sink = sink xor runOptimizedFrame(f.toLong(), f * 0.016f, divisor = 2)
        }

        val frames = 30
        val bean = (ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean)
            ?.takeIf { it.isThreadAllocatedMemorySupported }
        val cpuBean = bean?.takeIf { it.isCurrentThreadCpuTimeSupported && it.isThreadCpuTimeEnabled }
        fun nowTimerNanos(): Long = cpuBean?.currentThreadCpuTime ?: System.nanoTime()

        val tid = Thread.currentThread().threadId()
        val allocOverhead = if (bean != null) {
            val probeA = bean.getThreadAllocatedBytes(tid)
            val probeB = bean.getThreadAllocatedBytes(tid)
            (probeB - probeA).coerceAtLeast(0L)
        } else {
            0L
        }

        // Measure deterministic work counts and allocations, plus interleaved multi-round timing telemetry.
        val rounds = 3
        val legacyRoundNanos = LongArray(rounds)
        val optFullRoundNanos = LongArray(rounds)
        val optBalancedRoundNanos = LongArray(rounds)
        var legacyAllocBytes = 0L
        var optFullAllocBytes = 0L
        var measuredLegacyFaceOps = 0
        var measuredOptFullFaceOps = 0
        var measuredOptBalancedFaceOps = 0

        for (r in 0 until rounds) {
            legacyFaceOps = 0
            val legacyAllocBefore = bean?.getThreadAllocatedBytes(tid) ?: 0L
            val legacyStartNs = nowTimerNanos()
            for (f in 0 until frames) {
                sink = sink xor runLegacyFrame(f * 0.016f)
            }
            legacyRoundNanos[r] = (nowTimerNanos() - legacyStartNs).coerceAtLeast(1L)
            if (r == rounds - 1) {
                measuredLegacyFaceOps = legacyFaceOps
                legacyAllocBytes = if (bean != null) {
                    (bean.getThreadAllocatedBytes(tid) - legacyAllocBefore - allocOverhead).coerceAtLeast(0L)
                } else {
                    0L
                }
            }

            optFaceOps = 0
            val optFullAllocBefore = bean?.getThreadAllocatedBytes(tid) ?: 0L
            val optFullStartNs = nowTimerNanos()
            for (f in 0 until frames) {
                sink = sink xor runOptimizedFrame(f.toLong(), f * 0.016f, divisor = 1)
            }
            optFullRoundNanos[r] = (nowTimerNanos() - optFullStartNs).coerceAtLeast(1L)
            if (r == rounds - 1) {
                measuredOptFullFaceOps = optFaceOps
                optFullAllocBytes = if (bean != null) {
                    (bean.getThreadAllocatedBytes(tid) - optFullAllocBefore - allocOverhead).coerceAtLeast(0L)
                } else {
                    0L
                }
            }

            optFaceOps = 0
            val optBalancedStartNs = nowTimerNanos()
            for (f in 0 until frames) {
                sink = sink xor runOptimizedFrame(f.toLong(), f * 0.016f, divisor = 2)
            }
            optBalancedRoundNanos[r] = (nowTimerNanos() - optBalancedStartNs).coerceAtLeast(1L)
            if (r == rounds - 1) {
                measuredOptBalancedFaceOps = optFaceOps
            }
        }

        // Also measure steady-state allocations of the deformation + packing inner loop directly.
        val sampleFlex = prims.first().flexible!!
        val sampleRot = Quat(0.3f, -0.4f, 0.5f, 0.70710677f).normalized()
        val innerAllocBefore = bean?.getThreadAllocatedBytes(tid) ?: 0L
        for (f in 0 until frames) {
            val t = f * 0.016f
            for (i in 0 until 100) {
                for (fi in baseFaces.indices) {
                    val face = baseFaces[fi]
                    val written = sampleFlex.deformFaceInto(
                        face,
                        t,
                        scratch.positions,
                        scratch.normals,
                        worldRot = sampleRot,
                    )
                    Geometry.packDynamicVerticesInto(
                        written,
                        scratch.positions,
                        scratch.normals,
                        face.uvs,
                        face.indices,
                        packBuf,
                        scratch.boundsMinMax,
                        scratch.tangents,
                        scratch.bitangents,
                    )
                    sink = sink xor scratch.boundsMinMax[0].toRawBits()
                }
            }
        }
        val innerAllocBytes = if (bean != null) {
            (bean.getThreadAllocatedBytes(tid) - innerAllocBefore - allocOverhead).coerceAtLeast(0L)
        } else {
            0L
        }

        val legacyMsPerFrame = legacyRoundNanos.sorted()[rounds / 2] / 1_000_000.0 / frames
        val optFullMsPerFrame = optFullRoundNanos.sorted()[rounds / 2] / 1_000_000.0 / frames
        val optBalancedMsPerFrame = optBalancedRoundNanos.sorted()[rounds / 2] / 1_000_000.0 / frames
        val legacyBytesPerFrame = legacyAllocBytes / frames
        val optFullBytesPerFrame = optFullAllocBytes / frames
        val innerBytesPerFrame = innerAllocBytes / frames

        println(
            "FLEXI_BENCHMARK_500_PRIMS: " +
                "legacy=${"%.3f".format(legacyMsPerFrame)}ms/frame ($measuredLegacyFaceOps faceOps, ${legacyBytesPerFrame}B/frame), " +
                "optimized_FULL=${"%.3f".format(optFullMsPerFrame)}ms/frame ($measuredOptFullFaceOps faceOps, ${optFullBytesPerFrame}B/frame), " +
                "optimized_BALANCED=${"%.3f".format(optBalancedMsPerFrame)}ms/frame ($measuredOptBalancedFaceOps faceOps), " +
                "deform_and_pack_inner=${innerBytesPerFrame}B/frame, sink=$sink",
        )

        // Deterministic CPU-work reduction assertions (immune to shared CI runner jitter).
        val expectedLegacyOps = 500 * baseFaces.size * frames
        val expectedOptFullOps = 100 * baseFaces.size * frames
        val expectedOptBalancedOps = 50 * baseFaces.size * frames
        assertEquals(
            "Legacy path processes all 500 prims every frame",
            expectedLegacyOps,
            measuredLegacyFaceOps,
        )
        assertEquals(
            "Optimized FULL path must cull 400 off-screen/distant prims (80% work reduction vs legacy)",
            expectedOptFullOps,
            measuredOptFullFaceOps,
        )
        assertEquals(
            "Optimized BALANCED path must stagger updates by 2x (50% work reduction vs FULL, 90% vs legacy)",
            expectedOptBalancedOps,
            measuredOptBalancedFaceOps,
        )
        if (bean != null) {
            assertTrue("Legacy path allocates heavily ($legacyBytesPerFrame B/frame)", legacyBytesPerFrame > 100_000L)
            assertEquals(
                "Steady-state deformFaceInto + packDynamicVerticesInto must allocate 0 bytes/frame",
                0L,
                innerBytesPerFrame,
            )
            assertTrue(
                "Full stepper allocations ($optFullBytesPerFrame B/frame) must drop by >95% vs legacy ($legacyBytesPerFrame B/frame)",
                optFullBytesPerFrame * 20L < legacyBytesPerFrame,
            )
        }
    }

    @Test
    fun `expandedBoundingRadius covers gravity rotated onto local X or Y axes`() {
        val half = Vec3(0.5f, 0.5f, 0.5f)
        val scale = Vec3(1f, 1f, 1f)
        val flex = FlexibleParams(softness = 3, gravity = 3.0f, drag = 1.0f, wind = 0f, tension = 0.5f)
        val rot90Y = Quat(0f, kotlin.math.sin((Math.PI / 4.0).toFloat()), 0f, kotlin.math.cos((Math.PI / 4.0).toFloat()))

        val spineFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(0f, 0f, -0.5f, 0f, 0f, 0.5f, 0.1f, 0f, 0.5f),
            normals = floatArrayOf(0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f),
            uvs = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f),
            indices = intArrayOf(0, 1, 2),
        )
        val deformed = flex.deformFace(spineFace, timeSeconds = 0f, worldRot = rot90Y)
        val tipLocalDist = Vec3(deformed.positions[3], deformed.positions[4], deformed.positions[5]).length()
        val expanded = SharedFlexiblePrimPolicy.expandedBoundingRadius(half, scale, flex)
        assertTrue(
            "Rotation-invariant expandedBoundingRadius ($expanded) must enclose rotated tip distance ($tipLocalDist)",
            expanded >= tipLocalDist,
        )
    }

    @Test
    fun `resolveWorldWindDir uses DEFAULT_WIND_DIR when clear and normalizes active weather drift`() {
        assertEquals(FlexibleParams.DEFAULT_WIND_DIR, SharedFlexiblePrimPolicy.resolveWorldWindDir(null))
        assertEquals(FlexibleParams.DEFAULT_WIND_DIR, SharedFlexiblePrimPolicy.resolveWorldWindDir(WeatherFrame.CLEAR))

        val windyFrame = WeatherFrame.CLEAR.copy(windDriftX = 3f, windDriftY = 4f)
        val resolved = SharedFlexiblePrimPolicy.resolveWorldWindDir(windyFrame)
        assertEquals(0.6f, resolved.x, 1e-5f)
        assertEquals(0.8f, resolved.y, 1e-5f)
        assertEquals(0f, resolved.z, 1e-5f)
    }

    @Test
    fun `FilamentFlexiStepper and GlesDynamicGeometryStepper forward worldCenterRot to deformation`() {
        val spineFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(0f, 0f, -0.5f, 0f, 0f, 0.5f, 0.1f, 0f, 0.5f),
            normals = floatArrayOf(0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f),
            uvs = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f),
            indices = intArrayOf(0, 1, 2),
        )
        val faces = listOf(spineFace)
        val flex = FlexibleParams(softness = 2, gravity = 2.0f, drag = 1.0f, wind = 0f, tension = 1.0f)
        val rot90Y = Quat(0f, kotlin.math.sin((Math.PI / 4.0).toFloat()), 0f, kotlin.math.cos((Math.PI / 4.0).toFloat()))
        val obj = makeFlexPrim(localId = 77L, pos = Vec3(5f, 0f, 0f), flex = flex).copy(rotation = rot90Y)
        val scene = SceneStore().apply { putForTest(obj) }
        val camPos = floatArrayOf(0f, 0f, 0f)

        // 1. FilamentFlexiStepper
        var filamentTipX = 0f
        var filamentTipZ = 0f
        val filScratch = FlexiScratchBuffers()
        val updated = FilamentFlexiStepper.step(
            flexDrawnIds = setOf(77L),
            drawn = mapOf(77L to obj),
            scene = scene,
            elapsedSeconds = 0f,
            camPos = camPos,
            frustumCuller = null,
            frameIndex = 0L,
            stepDivisor = 1,
            scratch = filScratch,
            baseFlexMeshOf = { faces },
            facesOf = { listOf(0) },
            worldCenterPosOf = { it.position },
            worldCenterRotOf = { it.rotation },
            worldHalfExtentsOf = { Vec3(0.5f, 0.5f, 0.5f) },
            scaleOf = { it.scale },
            updateFaceVertices = { _, _, pos, _, _, _, bounds ->
                filamentTipX = pos[3]
                filamentTipZ = pos[5]
                bounds[0] = -0.5f
                bounds[1] = -0.5f
                bounds[2] = -0.5f
                bounds[3] = 0.5f
                bounds[4] = 0.5f
                bounds[5] = 0.5f
                true
            },
            onObjectBoundsUpdated = { _, _, _, _, _, _, _ -> },
        )
        assertEquals(1, updated)
        assertTrue("Filament rotated prim must bend laterally in local +X, got $filamentTipX", filamentTipX > 0.1f)
        assertEquals("Filament horizontal prim must not compress local Z", 0.5f, filamentTipZ, 1e-5f)

        // 2. GlesDynamicGeometryStepper fast path (deformFaceInto)
        val glesDrawn = makeGlesFlexDrawn(obj, faces).apply { worldCenterRot = rot90Y }
        var glesFastTipX = 0f
        var glesFastTipZ = 0f
        val glesScratch = FlexiScratchBuffers()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val _ = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = mapOf(77L to glesDrawn),
            animatedDrawnIds = emptySet(),
            flexDrawnIds = setOf(77L),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            elapsedSeconds = 0f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { _, _, _, _ -> false },
            updateStaticVertices = { _, _ -> },
            camPos = camPos,
            frustumCuller = null,
            frameIndex = 0L,
            flexiStepDivisor = 1,
            flexiScratch = glesScratch,
            updateStaticVerticesRaw = { _, _, pos, _, _, _ ->
                glesFastTipX = pos[3]
                glesFastTipZ = pos[5]
            },
        )
        assertTrue("GLES fast path rotated prim must bend laterally in local +X, got $glesFastTipX", glesFastTipX > 0.1f)
        assertEquals("GLES fast path horizontal prim must not compress local Z", 0.5f, glesFastTipZ, 1e-5f)

        // 3. GlesDynamicGeometryStepper fallback path (deformFace)
        var glesFallbackTipX = 0f
        var glesFallbackTipZ = 0f
        val _ = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = mapOf(77L to glesDrawn),
            animatedDrawnIds = emptySet(),
            flexDrawnIds = setOf(77L),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            elapsedSeconds = 0f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { _, _, _, _ -> false },
            updateStaticVertices = { _, deformed ->
                glesFallbackTipX = deformed.positions[3]
                glesFallbackTipZ = deformed.positions[5]
            },
            camPos = camPos,
            frustumCuller = null,
            frameIndex = 0L,
            flexiStepDivisor = 1,
            flexiScratch = null,
            updateStaticVerticesRaw = null,
        )
        assertTrue("GLES fallback rotated prim must bend laterally in local +X, got $glesFallbackTipX", glesFallbackTipX > 0.1f)
        assertEquals("GLES fallback horizontal prim must not compress local Z", 0.5f, glesFallbackTipZ, 1e-5f)
    }
}
