package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawnObject
import app.linkpoint.viewer.world.gles.GlesDynamicDrawnIndex
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.gles.GlesWorldRenderer
import app.linkpoint.viewer.world.gles.RetainedGlesDrawCache
import app.linkpoint.viewer.world.gles.computeGlesObjectSignature
import app.linkpoint.viewer.world.gles.shouldInvalidateDrawCacheForTextures
import app.linkpoint.viewer.world.gles.updateGlesObjectTransform
import app.linkpoint.viewer.world.gles.updateGlesRiggedPoseInPlace
import app.linkpoint.viewer.world.shared.SharedAvatarPoseCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GlesDynamicPoseCacheTest {
    private fun makeBuffer(
        faceIndex: Int = 0,
        isRigged: Boolean = false,
    ): GlesMeshBuffer = GlesMeshBuffer(
        vbo = faceIndex + 1,
        ibo = faceIndex + 101,
        indexCount = 36,
        indexType = 0x1403, // GL_UNSIGNED_SHORT
        vertexCount = 24,
        faceIndex = faceIndex,
        isRigged = isRigged,
        boundsCenter = Vec3.ZERO,
        boundsHalfExtents = Vec3(0.5f, 0.5f, 0.5f),
    )

    private fun makeAvatarObject(
        localId: Long,
        pos: Vec3 = Vec3(128f, 128f, 25f),
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0x1000L, localId),
        pcode = PCode.AVATAR,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = Vec3(0.45f, 0.6f, 1.8f),
    )

    private fun makeStaticPrim(
        localId: Long,
        pos: Vec3 = Vec3(128f, 130f, 25f),
        flexible: FlexibleParams? = null,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0x2000L, localId),
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = Vec3(1f, 1f, 1f),
        params = PrimParams(),
        flexible = flexible,
    )

    private fun makeGpuSkinnedAvatarDrawn(localId: Long): GlesDrawnObject {
        val skin = AvatarBodyMesh.SKIN
        val faces = AvatarBodyMesh.FACES
        val compacted = faces.map { MeshSkinner.compactFaceJoints(it, skin.jointNames.size, 56)!! }
        val bufs = compacted.map { makeBuffer(faceIndex = it.face.faceIndex, isRigged = true) }
        val activeJoints = compacted.map { it.activeJointIndices }
        val boneCounts = IntArray(bufs.size) { idx -> activeJoints[idx].size }
        return GlesDrawnObject(
            localId = localId,
            signature = 1,
            faces = bufs,
            apps = List(bufs.size) { null },
            ownsFaces = false,
            ownerAvatarLocalId = localId,
            isGpuSkinned = true,
            boneCount = boneCounts.maxOrNull() ?: 0,
            faceActiveJoints = activeJoints,
            faceBoneCounts = boneCounts,
            geometryKind = "AvatarBody",
        )
    }

    private fun makeCpuSkinnedAvatarDrawn(localId: Long): GlesDrawnObject {
        val bufs = AvatarBodyMesh.FACES.map { makeBuffer(faceIndex = it.faceIndex, isRigged = false) }
        return GlesDrawnObject(
            localId = localId,
            signature = 1,
            faces = bufs,
            apps = List(bufs.size) { null },
            ownsFaces = false,
            ownerAvatarLocalId = localId,
            isGpuSkinned = false,
            geometryKind = "AvatarBody",
        )
    }

    private fun buildDrawItemsFor(drawn: Map<Long, GlesDrawnObject>): List<GlesDrawItem<GlesMeshBuffer>> {
        val items = ArrayList<GlesDrawItem<GlesMeshBuffer>>(drawn.size)
        for ((localId, d) in drawn.entries) {
            for (i in d.faces.indices) {
                val buf = d.faces[i]
                val faceBones = d.faceBoneScratch?.getOrNull(i) ?: d.boneScratch
                val faceBoneCount = d.faceBoneCounts?.getOrNull(i) ?: d.boneCount
                val canDrawRigged = d.isGpuSkinned && buf.isRigged && faceBones != null && faceBoneCount > 0
                items +=
                    GlesDrawItem(
                        localId = localId,
                        mesh = buf,
                        modelMatrix = d.tx,
                        textureGlId = 1,
                        colorR = 1f,
                        colorG = 1f,
                        colorB = 1f,
                        colorA = 1f,
                        isRigged = canDrawRigged,
                        boneMatrices = if (canDrawRigged) faceBones else null,
                        boneCount = if (canDrawRigged) faceBoneCount else 0,
                        distSq = (localId % 100L).toFloat(),
                        skeletonGroupKey = if (canDrawRigged) localId else 0L,
                    )
            }
        }
        return items
    }

    @Test
    fun `advancing poseRevision updates GPU and CPU skinned avatars in place without rebuilding draw cache`() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val index = GlesDynamicDrawnIndex()
        val drawn = HashMap<Long, GlesDrawnObject>()

        val gpuAv = makeAvatarObject(localId = 10L)
        val cpuAv = makeAvatarObject(localId = 20L, pos = Vec3(130f, 128f, 25f))
        scene.putForTest(gpuAv)
        scene.putForTest(cpuAv)

        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(128f, 120f, 25f),
        )

        val gpuDrawn = makeGpuSkinnedAvatarDrawn(gpuAv.localId)
        val cpuDrawn = makeCpuSkinnedAvatarDrawn(cpuAv.localId)

        // First allocation returns true so initial build gets valid boneScratch / faceBoneScratch references.
        val initialPose = tracker.poseFor(gpuAv.localId)!!
        assertTrue(
            "Initial GPU boneScratch allocation must report reference change",
            updateGlesRiggedPoseInPlace(
                d = gpuDrawn,
                skin = AvatarBodyMesh.SKIN,
                pose = initialPose,
                rawFaces = AvatarBodyMesh.FACES,
                flattenBonePalette = tracker::flattenBonePalette,
                updateStaticVertices = { _, _ -> },
            ),
        )
        gpuDrawn.appliedPoseRevision = tracker.stateFor(gpuAv.localId)!!.poseRevision
        cpuDrawn.appliedPoseRevision = tracker.stateFor(cpuAv.localId)!!.poseRevision

        drawn[gpuAv.localId] = gpuDrawn
        drawn[cpuAv.localId] = cpuDrawn
        index.register(gpuAv, gpuDrawn)
        index.register(cpuAv, cpuDrawn)

        val drawCache = RetainedGlesDrawCache<GlesMeshBuffer>(cameraCellMeters = 1.0f)
        val initialBuckets =
            drawCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        assertEquals(1L, drawCache.rebuildCount)
        assertEquals(0L, drawCache.reuseHits)

        val cachedGpuItem = initialBuckets.opaque.first { it.localId == gpuAv.localId && it.isRigged }
        val cachedBoneArrayRef = cachedGpuItem.boneMatrices!!
        val initialBoneSnapshot = cachedBoneArrayRef.copyOf()

        var cpuVertexUploads = 0
        for (frame in 1..10) {
            // Advance poseRevision with a visibly different walking phase on both avatars.
            val gpuState = tracker.stateFor(gpuAv.localId)!!
            gpuState.pose = AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = frame * 0.15f)
            gpuState.poseRevision += 1L

            val cpuState = tracker.stateFor(cpuAv.localId)!!
            cpuState.pose = AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = frame * 0.15f)
            cpuState.poseRevision += 1L

            val invalidated =
                GlesWorldRenderer.GlesDynamicGeometryStepper.step(
                    drawn = drawn,
                    animatedDrawnIds = index.animatedDrawnIds,
                    flexDrawnIds = index.flexDrawnIds,
                    scene = scene,
                    avatarTracker = tracker,
                    dt = 0.016f,
                    nowNanos = 1_000_000_000L + frame * 16_000_000L,
                    elapsedSeconds = frame * 0.016f,
                    updateObjectTransform = { _, _, _, _, _, _ -> },
                    updateRiggedPose = { d, skin, pose, rawFaces ->
                        updateGlesRiggedPoseInPlace(
                            d = d,
                            skin = skin,
                            pose = pose,
                            rawFaces = rawFaces,
                            flattenBonePalette = tracker::flattenBonePalette,
                            updateStaticVertices = { _, _ -> cpuVertexUploads++ },
                        )
                    },
                    updateStaticVertices = { _, _ -> cpuVertexUploads++ },
                )

            assertFalse("Steady-state in-place pose update must not invalidate draw cache", invalidated)
            if (invalidated) drawCache.invalidate()

            val buckets =
                drawCache.getOrRebuild(
                    sceneVersion = scene.structuralVersion,
                    glowOn = true,
                    camX = 128f,
                    camY = 120f,
                    camZ = 25f,
                    hasPendingTextures = false,
                ) { error("RetainedGlesDrawCache should not rebuild on steady-state pose updates") }

            assertSame(initialBuckets, buckets)
            assertEquals(1L, drawCache.rebuildCount)
            assertEquals(frame.toLong(), drawCache.reuseHits)
        }

        // Verify the cached GlesDrawItem still holds the exact same FloatArray reference, mutated in place.
        assertSame(cachedBoneArrayRef, gpuDrawn.faceBoneScratch!![0])
        assertFalse(
            "Bone matrices must have been updated in place",
            initialBoneSnapshot.contentEquals(cachedBoneArrayRef),
        )
        assertTrue("CPU-skinned avatar faces must have received in-place vertex updates", cpuVertexUploads >= 10)
    }

    @Test
    fun `toggling jellyDolled or uploading a newly completed texture still invalidates and rebuilds draw cache`() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val index = GlesDynamicDrawnIndex()
        val drawn = HashMap<Long, GlesDrawnObject>()

        val av = makeAvatarObject(localId = 42L)
        scene.putForTest(av)
        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(128f, 120f, 25f),
        )

        val avDrawn = makeGpuSkinnedAvatarDrawn(av.localId)
        updateGlesRiggedPoseInPlace(
            d = avDrawn,
            skin = AvatarBodyMesh.SKIN,
            pose = tracker.poseFor(av.localId)!!,
            rawFaces = AvatarBodyMesh.FACES,
            flattenBonePalette = tracker::flattenBonePalette,
            updateStaticVertices = { _, _ -> },
        )
        avDrawn.appliedPoseRevision = tracker.stateFor(av.localId)!!.poseRevision
        drawn[av.localId] = avDrawn
        index.register(av, avDrawn)

        val drawCache = RetainedGlesDrawCache<GlesMeshBuffer>(cameraCellMeters = 1.0f)
        val b0 =
            drawCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        assertEquals(1L, drawCache.rebuildCount)

        // 1. Pending textures with zero newly uploaded textures and unchanged material version -> NO rebuild.
        assertFalse(
            shouldInvalidateDrawCacheForTextures(
                preUploadedCount = 0,
                hasPendingDrawTextures = true,
                materialVersion = 3L,
                lastMaterialVersion = 3L,
            ),
        )
        val bIdle =
            drawCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { error("Pending textures without new uploads must not force rebuild") }
        assertSame(b0, bIdle)
        assertEquals(1L, drawCache.rebuildCount)
        assertEquals(1L, drawCache.reuseHits)

        // 2. Toggling jellyDolled -> MUST invalidate and rebuild.
        tracker.stateFor(av.localId)!!.jellyDolled = true
        val jellyInvalidated =
            GlesWorldRenderer.GlesDynamicGeometryStepper.step(
                drawn = drawn,
                animatedDrawnIds = index.animatedDrawnIds,
                flexDrawnIds = index.flexDrawnIds,
                scene = scene,
                avatarTracker = tracker,
                dt = 0.016f,
                nowNanos = 1_016_000_000L,
                elapsedSeconds = 0.016f,
                updateObjectTransform = { _, _, _, _, _, _ -> },
                updateRiggedPose = { d, skin, pose, rawFaces ->
                    updateGlesRiggedPoseInPlace(d, skin, pose, rawFaces, tracker::flattenBonePalette) { _, _ -> }
                },
                updateStaticVertices = { _, _ -> },
            )
        assertTrue("Toggling jellyDolled must invalidate draw cache", jellyInvalidated)
        drawCache.invalidate()
        val bAfterJelly =
            drawCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        assertNotSame(b0, bAfterJelly)
        assertEquals(2L, drawCache.rebuildCount)

        // 3. Newly completed texture upload (preUploadedCount > 0) -> MUST invalidate and rebuild.
        assertTrue(
            shouldInvalidateDrawCacheForTextures(
                preUploadedCount = 1,
                hasPendingDrawTextures = true,
                materialVersion = 3L,
                lastMaterialVersion = 3L,
            ),
        )
        drawCache.invalidate()
        val bAfterTex =
            drawCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        assertNotSame(bAfterJelly, bAfterTex)
        assertEquals(3L, drawCache.rebuildCount)

        // 4. Newly completed PBR material while pending -> MUST invalidate.
        assertTrue(
            shouldInvalidateDrawCacheForTextures(
                preUploadedCount = 0,
                hasPendingDrawTextures = true,
                materialVersion = 4L,
                lastMaterialVersion = 3L,
            ),
        )

        // 5. Newly completed legacy material while pending -> MUST invalidate.
        assertTrue(
            shouldInvalidateDrawCacheForTextures(
                preUploadedCount = 0,
                hasPendingDrawTextures = true,
                materialVersion = 4L,
                lastMaterialVersion = 4L,
                legacyMaterialVersion = 2L,
                lastLegacyMaterialVersion = 1L,
            ),
        )

        // 6. Newly completed legacy material even when hasPendingDrawTextures is false (peek/isPending race) -> MUST invalidate.
        assertTrue(
            shouldInvalidateDrawCacheForTextures(
                preUploadedCount = 0,
                hasPendingDrawTextures = false,
                materialVersion = 4L,
                lastMaterialVersion = 4L,
                legacyMaterialVersion = 3L,
                lastLegacyMaterialVersion = 2L,
            ),
        )

        // 7. Unchanged legacy material version (including null fetcher 0L == 0L) -> NO invalidation.
        assertFalse(
            shouldInvalidateDrawCacheForTextures(
                preUploadedCount = 0,
                hasPendingDrawTextures = true,
                materialVersion = 4L,
                lastMaterialVersion = 4L,
                legacyMaterialVersion = 0L,
                lastLegacyMaterialVersion = 0L,
            ),
        )
    }

    @Test
    fun `dynamic drawn index tracks only animated and flexible objects and cleans up on remove and clear`() {
        val index = GlesDynamicDrawnIndex()
        val staticPrim = makeStaticPrim(localId = 1L)
        val staticDrawn = GlesDrawnObject(localId = 1L, signature = 1, faces = listOf(makeBuffer()), apps = listOf(null))

        val flexPrim = makeStaticPrim(localId = 2L, flexible = FlexibleParams())
        val flexFaces = PrimVolume.build(PrimParams()).faces
        val flexDrawn =
            GlesDrawnObject(
                localId = 2L,
                signature = 2,
                faces = flexFaces.map { makeBuffer(faceIndex = it.faceIndex) },
                apps = List(flexFaces.size) { null },
                baseFlexMesh = flexFaces,
            )

        val av = makeAvatarObject(localId = 3L)
        val avDrawn = makeGpuSkinnedAvatarDrawn(localId = 3L)

        index.register(staticPrim, staticDrawn)
        index.register(flexPrim, flexDrawn)
        index.register(av, avDrawn)

        assertFalse(1L in index.animatedDrawnIds)
        assertFalse(1L in index.flexDrawnIds)
        assertEquals(setOf(3L), index.animatedDrawnIds)
        assertEquals(setOf(2L), index.flexDrawnIds)

        index.remove(3L)
        assertTrue(index.animatedDrawnIds.isEmpty())
        assertEquals(setOf(2L), index.flexDrawnIds)

        index.clear()
        assertTrue(index.animatedDrawnIds.isEmpty())
        assertTrue(index.flexDrawnIds.isEmpty())
    }

    @Test
    fun `benchmark 60 frames with 1500 static objects and 10 animated avatars confirms over 95 percent cache hit rate`() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val index = GlesDynamicDrawnIndex()
        val drawn = HashMap<Long, GlesDrawnObject>(1510)

        // Populate 1,500 static world prims.
        for (i in 1..1500) {
            val id = i.toLong()
            val prim = makeStaticPrim(localId = id, pos = Vec3(100f + (i % 50), 100f + (i / 50), 25f))
            val d = GlesDrawnObject(localId = id, signature = i, faces = listOf(makeBuffer()), apps = listOf(null))
            scene.putForTest(prim)
            drawn[id] = d
            index.register(prim, d)
        }

        // Populate 10 animated GPU-skinned avatars.
        val avatarIds = LongArray(10) { idx -> 10_000L + idx }
        for (avId in avatarIds) {
            val av = makeAvatarObject(localId = avId, pos = Vec3(128f, 128f, 25f))
            scene.putForTest(av)
            val d = makeGpuSkinnedAvatarDrawn(avId)
            drawn[avId] = d
            index.register(av, d)
        }

        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(128f, 120f, 25f),
        )
        for (avId in avatarIds) {
            val d = drawn[avId]!!
            val st = tracker.stateFor(avId)!!
            updateGlesRiggedPoseInPlace(d, AvatarBodyMesh.SKIN, st.pose, AvatarBodyMesh.FACES, tracker::flattenBonePalette) { _, _ -> }
            d.appliedPoseRevision = st.poseRevision
        }

        assertEquals(10, index.animatedDrawnIds.size)
        assertEquals(0, index.flexDrawnIds.size)

        val totalFrames = 60
        // Precompute poses outside the timed loops so the benchmark measures stepDynamicGeometry
        // and RetainedGlesDrawCache overhead directly without AvatarRig.computePose noise.
        val framePoses =
            Array(totalFrames) { frame ->
                AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = frame * 0.016f)
            }

        // Brief JIT warmup before measuring.
        val warmupCache = RetainedGlesDrawCache<GlesMeshBuffer>(cameraCellMeters = 1.0f)
        repeat(5) { w ->
            for (avId in avatarIds) {
                val st = tracker.stateFor(avId)!!
                st.pose = framePoses[w]
                st.poseRevision += 1L
            }
            GlesWorldRenderer.GlesDynamicGeometryStepper.step(
                drawn = drawn,
                animatedDrawnIds = index.animatedDrawnIds,
                flexDrawnIds = index.flexDrawnIds,
                scene = scene,
                avatarTracker = tracker,
                dt = 0.016f,
                nowNanos = 1_500_000_000L + w * 16_000_000L,
                elapsedSeconds = w * 0.016f,
                updateObjectTransform = { _, _, _, _, _, _ -> },
                updateRiggedPose = { d, skin, pose, rawFaces ->
                    updateGlesRiggedPoseInPlace(d, skin, pose, rawFaces, tracker::flattenBonePalette) { _, _ -> }
                },
                updateStaticVertices = { _, _ -> },
            )
            warmupCache.invalidate()
            warmupCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        }

        // Baseline: full-scene scan + invalidate RetainedGlesDrawCache every frame on poseRevision change.
        val baselineCache = RetainedGlesDrawCache<GlesMeshBuffer>(cameraCellMeters = 1.0f)
        val baselineStart = System.nanoTime()
        for (frame in 0 until totalFrames) {
            val pose = framePoses[frame]
            for (avId in avatarIds) {
                val st = tracker.stateFor(avId)!!
                st.pose = pose
                st.poseRevision += 1L
            }
            var invalidated = false
            for ((localId, d) in drawn.entries) {
                val o = scene.get(localId) ?: continue
                if (o.isAvatar) {
                    val st = tracker.stateFor(localId) ?: continue
                    if (d.appliedPoseRevision != st.poseRevision) {
                        updateGlesRiggedPoseInPlace(
                            d = d,
                            skin = AvatarBodyMesh.SKIN,
                            pose = st.pose,
                            rawFaces = AvatarBodyMesh.FACES,
                            flattenBonePalette = tracker::flattenBonePalette,
                            updateStaticVertices = { _, _ -> },
                        )
                        d.appliedPoseRevision = st.poseRevision
                        invalidated = true
                    }
                }
            }
            if (invalidated) baselineCache.invalidate()
            baselineCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        }
        val baselineNanos = System.nanoTime() - baselineStart

        // Optimized: iterate only animatedDrawnIds & skip in-place pose invalidation.
        val optimizedCache = RetainedGlesDrawCache<GlesMeshBuffer>(cameraCellMeters = 1.0f)
        val optimizedStart = System.nanoTime()
        for (frame in 0 until totalFrames) {
            val pose = framePoses[frame]
            for (avId in avatarIds) {
                val st = tracker.stateFor(avId)!!
                st.pose = pose
                st.poseRevision += 1L
            }
            val invalidated =
                GlesWorldRenderer.GlesDynamicGeometryStepper.step(
                    drawn = drawn,
                    animatedDrawnIds = index.animatedDrawnIds,
                    flexDrawnIds = index.flexDrawnIds,
                    scene = scene,
                    avatarTracker = tracker,
                    dt = 0.016f,
                    nowNanos = 2_000_000_000L + frame * 16_000_000L,
                    elapsedSeconds = frame * 0.016f,
                    updateObjectTransform = { _, _, _, _, _, _ -> },
                    updateRiggedPose = { d, skin, pose, rawFaces ->
                        updateGlesRiggedPoseInPlace(d, skin, pose, rawFaces, tracker::flattenBonePalette) { _, _ -> }
                    },
                    updateStaticVertices = { _, _ -> },
                )
            if (invalidated) optimizedCache.invalidate()
            optimizedCache.getOrRebuild(
                sceneVersion = scene.structuralVersion,
                glowOn = true,
                camX = 128f,
                camY = 120f,
                camZ = 25f,
                hasPendingTextures = false,
            ) { buildDrawItemsFor(drawn) }
        }
        val optimizedNanos = System.nanoTime() - optimizedStart

        val baselineHitRate = baselineCache.reuseHits.toDouble() / totalFrames.toDouble()
        val optimizedHitRate = optimizedCache.reuseHits.toDouble() / totalFrames.toDouble()

        println(
            "GLES 60-frame benchmark (1500 static + 10 avatars): " +
                "baseline hitRate=${"%.1f".format(baselineHitRate * 100.0)}% (${baselineNanos / 1_000_000.0} ms), " +
                "optimized hitRate=${"%.1f".format(optimizedHitRate * 100.0)}% (${optimizedNanos / 1_000_000.0} ms), " +
                "speedup=${"%.2f".format(baselineNanos.toDouble() / optimizedNanos.coerceAtLeast(1L).toDouble())}x",
        )

        assertEquals("Baseline must suffer 0% hit rate when invalidating on every pose", 0L, baselineCache.reuseHits)
        assertEquals(totalFrames.toLong(), baselineCache.rebuildCount)
        assertEquals("Optimized path must rebuild only once on frame 0", 1L, optimizedCache.rebuildCount)
        assertEquals((totalFrames - 1).toLong(), optimizedCache.reuseHits)
        assertTrue(
            "Optimized RetainedGlesDrawCache hit rate ($optimizedHitRate) must exceed 95%",
            optimizedHitRate > 0.95,
        )
        assertTrue(
            "Optimized per-frame CPU time (${optimizedNanos}ns) must be faster than baseline (${baselineNanos}ns)",
            optimizedNanos < baselineNanos,
        )
    }

    @Test
    fun updateGlesObjectTransformReturnsEarlyOnNullAttachmentAnchor() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator()
        val avatar = makeAvatarObject(localId = 10L, pos = Vec3(100f, 100f, 25f))
        val attachRoot = SimObject(
            localId = 20L,
            fullId = UUID(0x3000L, 20L),
            parentId = 10L,
            pcode = PCode.PRIM,
            attachmentPoint = 1,
            position = Vec3(0.1f, 0f, 0f),
        )
        // Orphan child whose parentId points to a missing intermediate prim so
        // scene.relativeTransform(child, attachRoot) returns null.
        val orphanChild = SimObject(
            localId = 21L,
            fullId = UUID(0x3000L, 21L),
            parentId = 9999L,
            pcode = PCode.PRIM,
            position = Vec3(0.2f, 0.3f, 0.4f),
            scale = Vec3(0.5f, 0.5f, 0.5f),
        )
        scene.putForTest(avatar)
        scene.putForTest(attachRoot)
        scene.putForTest(orphanChild)

        val drawnObj = GlesDrawnObject(
            localId = orphanChild.localId,
            signature = 1,
            faces = listOf(makeBuffer()),
            apps = listOf(null),
            ownsFaces = false,
            ownerAvatarLocalId = avatar.localId,
            isBodyAttachment = true,
            isRiggedAttachment = false,
        )
        val priorPos = Vec3(42f, 43f, 44f)
        val priorRot = Quat.fromEulerDegrees(0f, 0f, 45f)
        val priorScale = Vec3(2f, 2f, 2f)
        drawnObj.worldCenterPos = priorPos
        drawnObj.worldCenterRot = priorRot
        drawnObj.appliedScale = priorScale

        updateGlesObjectTransform(
            d = drawnObj,
            o = orphanChild,
            pos = avatar.position,
            rot = avatar.rotation,
            ownerAv = avatar,
            attachRoot = attachRoot,
            avatarTracker = tracker,
            scene = scene,
        )

        assertEquals(priorPos, drawnObj.worldCenterPos)
        assertEquals(priorRot, drawnObj.worldCenterRot)
        assertEquals(priorScale, drawnObj.appliedScale)
    }

    @Test
    fun glesDynamicGeometryStepperDistanceGatesRiggedAttachmentReskinning() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator()
        val nearAvatar = makeAvatarObject(localId = 1L, pos = Vec3(10f, 0f, 25f))
        val midAvatar = makeAvatarObject(localId = 2L, pos = Vec3(70f, 0f, 25f))
        val farAvatar = makeAvatarObject(localId = 3L, pos = Vec3(120f, 0f, 25f))

        val cpuNearAttach = SimObject(
            localId = 101L,
            fullId = UUID(0x4000L, 101L),
            parentId = nearAvatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 1,
        )
        val cpuMidAttach = SimObject(
            localId = 102L,
            fullId = UUID(0x4000L, 102L),
            parentId = midAvatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 1,
        )
        val gpuMidAttach = SimObject(
            localId = 103L,
            fullId = UUID(0x4000L, 103L),
            parentId = midAvatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 5,
        )
        val gpuFarAttach = SimObject(
            localId = 104L,
            fullId = UUID(0x4000L, 104L),
            parentId = farAvatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 5,
        )

        listOf(nearAvatar, midAvatar, farAvatar, cpuNearAttach, cpuMidAttach, gpuMidAttach, gpuFarAttach).forEach {
            scene.putForTest(it)
        }
        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(0f, 0f, 25f),
        )
        listOf(nearAvatar, midAvatar, farAvatar).forEach { av ->
            tracker.stateFor(av.localId)!!.poseRevision += 1L
        }

        val fakeDecoded = LlMesh.Decoded(
            lod = "high_lod",
            faces = AvatarBodyMesh.FACES,
            hasSkin = true,
            skin = AvatarBodyMesh.SKIN,
        )
        fun makeRiggedAttachDrawn(
            localId: Long,
            ownerId: Long,
            isGpuSkinned: Boolean,
        ): GlesDrawnObject = GlesDrawnObject(
            localId = localId,
            signature = 1,
            faces = listOf(makeBuffer(isRigged = isGpuSkinned)),
            apps = listOf(null),
            ownsFaces = false,
            ownerAvatarLocalId = ownerId,
            isBodyAttachment = true,
            isRiggedAttachment = true,
            isGpuSkinned = isGpuSkinned,
            riggedDecoded = fakeDecoded,
        )

        val dCpuNear = makeRiggedAttachDrawn(101L, nearAvatar.localId, isGpuSkinned = false)
        val dCpuMid = makeRiggedAttachDrawn(102L, midAvatar.localId, isGpuSkinned = false)
        val dGpuMid = makeRiggedAttachDrawn(103L, midAvatar.localId, isGpuSkinned = true)
        val dGpuFar = makeRiggedAttachDrawn(104L, farAvatar.localId, isGpuSkinned = true)

        val drawn = mapOf(
            101L to dCpuNear,
            102L to dCpuMid,
            103L to dGpuMid,
            104L to dGpuFar,
        )
        val reskinnedIds = mutableSetOf<Long>()

        GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = drawn,
            animatedDrawnIds = drawn.keys,
            flexDrawnIds = emptySet(),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_016_000_000L,
            elapsedSeconds = 0.016f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { d, _, _, _ ->
                reskinnedIds += d.localId
                false
            },
            updateStaticVertices = { _, _ -> },
            camPos = floatArrayOf(0f, 0f, 25f),
            maxSkinDistance = GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_SKIN_DISTANCE,
            maxGpuSkinDistance = GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_GPU_SKIN_DISTANCE,
        )

        assertTrue("CPU-skinned attachment within 48m must reskin", 101L in reskinnedIds)
        assertFalse("CPU-skinned attachment beyond 48m (70m) must skip reskin", 102L in reskinnedIds)
        assertTrue("GPU-skinned attachment within 96m (70m) must reskin", 103L in reskinnedIds)
        assertFalse("GPU-skinned attachment beyond 96m (120m) must skip reskin", 104L in reskinnedIds)
    }

    @Test
    fun rendererObjectSignaturesInvalidateWhenAttachmentPointChanges() {
        val obj = makeStaticPrim(localId = 500L)

        val filamentChest = computeWorldObjectSignature(obj, meshLod = "high", ownerKey = 10L, attachmentPoint = 1)
        val filamentChestSame = computeWorldObjectSignature(obj, meshLod = "high", ownerKey = 10L, attachmentPoint = 1)
        val filamentLeftHand = computeWorldObjectSignature(obj, meshLod = "high", ownerKey = 10L, attachmentPoint = 5)
        val filamentDetached = computeWorldObjectSignature(obj, meshLod = "high", ownerKey = 10L, attachmentPoint = 0)

        assertEquals(filamentChest, filamentChestSame)
        assertNotEquals(filamentChest, filamentLeftHand)
        assertNotEquals(filamentChest, filamentDetached)

        val glesChest = computeGlesObjectSignature(obj, lod = "high", ownerKey = 10L, attachmentPoint = 1)
        val glesChestSame = computeGlesObjectSignature(obj, lod = "high", ownerKey = 10L, attachmentPoint = 1)
        val glesLeftHand = computeGlesObjectSignature(obj, lod = "high", ownerKey = 10L, attachmentPoint = 5)
        val glesDetached = computeGlesObjectSignature(obj, lod = "high", ownerKey = 10L, attachmentPoint = 0)

        assertEquals(glesChest, glesChestSame)
        assertNotEquals(glesChest, glesLeftHand)
        assertNotEquals(glesChest, glesDetached)
    }
}
