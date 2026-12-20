package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.AvatarMotionPose
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.FlexibleParams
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
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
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

        // 1. Pending textures with no structural texture rebuild and unchanged material version -> NO rebuild.
        assertFalse(
            shouldInvalidateDrawCacheForTextures(
                textureUpdateRequiresRebuild = false,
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

        // 3. Structural texture transition (e.g. silhouette reveal / fully transparent hide) -> MUST invalidate and rebuild.
        assertTrue(
            shouldInvalidateDrawCacheForTextures(
                textureUpdateRequiresRebuild = true,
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
                textureUpdateRequiresRebuild = false,
                hasPendingDrawTextures = true,
                materialVersion = 4L,
                lastMaterialVersion = 3L,
            ),
        )

        // 5. Newly completed legacy material while pending -> MUST invalidate.
        assertTrue(
            shouldInvalidateDrawCacheForTextures(
                textureUpdateRequiresRebuild = false,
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
                textureUpdateRequiresRebuild = false,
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
                textureUpdateRequiresRebuild = false,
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
    fun `60 frames with 1500 static objects and 10 animated avatars confirms over 95 percent cache hit rate`() {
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
        // Precompute poses outside the loops so they exercise stepDynamicGeometry
        // and RetainedGlesDrawCache directly without AvatarRig.computePose noise.
        val framePoses =
            Array(totalFrames) { frame ->
                AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = frame * 0.016f)
            }

        // Brief JIT warmup before the counted loops.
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

        // Optimized: iterate only animatedDrawnIds & skip in-place pose invalidation.
        val optimizedCache = RetainedGlesDrawCache<GlesMeshBuffer>(cameraCellMeters = 1.0f)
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

        val baselineHitRate = baselineCache.reuseHits.toDouble() / totalFrames.toDouble()
        val optimizedHitRate = optimizedCache.reuseHits.toDouble() / totalFrames.toDouble()

        println(
            "GLES 60-frame cache work (1500 static + 10 avatars): " +
                "baseline hitRate=${"%.1f".format(baselineHitRate * 100.0)}% " +
                "(rebuilds=${baselineCache.rebuildCount}), " +
                "optimized hitRate=${"%.1f".format(optimizedHitRate * 100.0)}% " +
                "(rebuilds=${optimizedCache.rebuildCount})",
        )

        assertEquals("Baseline must suffer 0% hit rate when invalidating on every pose", 0L, baselineCache.reuseHits)
        assertEquals(totalFrames.toLong(), baselineCache.rebuildCount)
        assertEquals("Optimized path must rebuild only once on frame 0", 1L, optimizedCache.rebuildCount)
        assertEquals((totalFrames - 1).toLong(), optimizedCache.reuseHits)
        assertTrue(
            "Optimized RetainedGlesDrawCache hit rate ($optimizedHitRate) must exceed 95%",
            optimizedHitRate > 0.95,
        )
        // Deterministic work proof replacing the wall-clock speedup sample: the optimized
        // path performs exactly one draw-cache rebuild where the baseline performs one per
        // frame, so avoided rebuild work is totalFrames:1 on every runner, loaded or not.
        assertTrue(
            "Optimized rebuild work (${optimizedCache.rebuildCount}) must be at least 10x " +
                "less than baseline (${baselineCache.rebuildCount})",
            baselineCache.rebuildCount >= 10L * optimizedCache.rebuildCount,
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
            riggedSkin = AvatarBodyMesh.SKIN,
            cpuSkinningFaces = if (isGpuSkinned) null else AvatarBodyMesh.FACES,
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
    fun glesDynamicGeometryStepperSkipsJellyDolledAvatarBodyReskinningAndRefreshesOnRestore() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val gpuAv = makeAvatarObject(localId = 301L, pos = Vec3(10f, 0f, 25f))
        val cpuAv = makeAvatarObject(localId = 302L, pos = Vec3(12f, 0f, 25f))
        scene.putForTest(gpuAv)
        scene.putForTest(cpuAv)

        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(0f, 0f, 25f),
        )
        tracker.stateFor(gpuAv.localId)!!.jellyDolled = true
        tracker.stateFor(cpuAv.localId)!!.jellyDolled = true

        val gpuDrawn = makeGpuSkinnedAvatarDrawn(gpuAv.localId)
        val cpuDrawn = makeCpuSkinnedAvatarDrawn(cpuAv.localId)
        // Freshly created drawn objects start with appliedPoseRevision == -1L and must still get an initial bind.
        assertEquals(-1L, gpuDrawn.appliedPoseRevision)
        assertEquals(-1L, cpuDrawn.appliedPoseRevision)

        val drawn = mapOf(gpuAv.localId to gpuDrawn, cpuAv.localId to cpuDrawn)
        val gpuReskinned = mutableListOf<Long>()
        var cpuFaceUploads = 0

        val initialInvalidated = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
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
                gpuReskinned += d.localId
                false
            },
            updateStaticVertices = { _, _ -> cpuFaceUploads++ },
            camPos = floatArrayOf(0f, 0f, 25f),
        )
        assertTrue("Initial jellyDolled transition must invalidate draw cache", initialInvalidated)
        assertEquals("Initial bind must run for GPU avatar even when JellyDolled", listOf(gpuAv.localId), gpuReskinned)
        assertTrue("Initial bind must run for CPU avatar even when JellyDolled", cpuFaceUploads > 0)
        val initialRev = tracker.stateFor(gpuAv.localId)!!.poseRevision
        assertEquals(initialRev, gpuDrawn.appliedPoseRevision)
        assertEquals(initialRev, cpuDrawn.appliedPoseRevision)

        // Advance poseRevision while still JellyDolled: both GPU and CPU body reskinning must be skipped,
        // leaving appliedPoseRevision unchanged so restore triggers an immediate reskin.
        gpuReskinned.clear()
        cpuFaceUploads = 0
        tracker.stateFor(gpuAv.localId)!!.poseRevision = initialRev + 1L
        tracker.stateFor(cpuAv.localId)!!.poseRevision = initialRev + 1L

        val steadyInvalidated = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = drawn,
            animatedDrawnIds = drawn.keys,
            flexDrawnIds = emptySet(),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_032_000_000L,
            elapsedSeconds = 0.032f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { d, _, _, _ ->
                gpuReskinned += d.localId
                false
            },
            updateStaticVertices = { _, _ -> cpuFaceUploads++ },
            camPos = floatArrayOf(0f, 0f, 25f),
        )
        assertFalse("Steady-state JellyDolled avatar must not invalidate draw cache", steadyInvalidated)
        assertTrue("JellyDolled GPU avatar body must skip reskinning", gpuReskinned.isEmpty())
        assertEquals("JellyDolled CPU avatar body must skip reskinning", 0, cpuFaceUploads)
        assertEquals("appliedPoseRevision must stay unchanged when skipping GPU body", initialRev, gpuDrawn.appliedPoseRevision)
        assertEquals("appliedPoseRevision must stay unchanged when skipping CPU body", initialRev, cpuDrawn.appliedPoseRevision)

        // Restore from JellyDoll: must invalidate draw cache and reskin immediately.
        tracker.stateFor(gpuAv.localId)!!.jellyDolled = false
        tracker.stateFor(cpuAv.localId)!!.jellyDolled = false

        val restoreInvalidated = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = drawn,
            animatedDrawnIds = drawn.keys,
            flexDrawnIds = emptySet(),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_048_000_000L,
            elapsedSeconds = 0.048f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { d, _, _, _ ->
                gpuReskinned += d.localId
                false
            },
            updateStaticVertices = { _, _ -> cpuFaceUploads++ },
            camPos = floatArrayOf(0f, 0f, 25f),
        )
        assertTrue("Restoring from jellyDolled must invalidate draw cache", restoreInvalidated)
        assertEquals("Restored GPU avatar body must reskin immediately", listOf(gpuAv.localId), gpuReskinned)
        assertTrue("Restored CPU avatar body must reskin immediately", cpuFaceUploads > 0)
        assertEquals(initialRev + 1L, gpuDrawn.appliedPoseRevision)
        assertEquals(initialRev + 1L, cpuDrawn.appliedPoseRevision)
    }

    @Test
    fun glesDynamicGeometryStepperDistanceGatesAvatarBodyReskinningAndPreservesSelf() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val cpuNearAv = makeAvatarObject(localId = 401L, pos = Vec3(10f, 0f, 25f))
        val cpuMidAv = makeAvatarObject(localId = 402L, pos = Vec3(70f, 0f, 25f))
        val gpuMidAv = makeAvatarObject(localId = 403L, pos = Vec3(70f, 0f, 25f))
        val gpuFarAv = makeAvatarObject(localId = 404L, pos = Vec3(120f, 0f, 25f))
        val selfFarAv = makeAvatarObject(localId = 405L, pos = Vec3(120f, 0f, 25f))
        val firstBindFarAv = makeAvatarObject(localId = 406L, pos = Vec3(120f, 0f, 25f))

        listOf(cpuNearAv, cpuMidAv, gpuMidAv, gpuFarAv, selfFarAv, firstBindFarAv).forEach {
            scene.putForTest(it)
        }
        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = selfFarAv.fullId,
            cameraPos = Vec3(0f, 0f, 25f),
        )

        val dCpuNear = makeCpuSkinnedAvatarDrawn(cpuNearAv.localId).apply { appliedPoseRevision = 1L }
        val dCpuMid = makeCpuSkinnedAvatarDrawn(cpuMidAv.localId).apply { appliedPoseRevision = 1L }
        val dGpuMid = makeGpuSkinnedAvatarDrawn(gpuMidAv.localId).apply { appliedPoseRevision = 1L }
        val dGpuFar = makeGpuSkinnedAvatarDrawn(gpuFarAv.localId).apply { appliedPoseRevision = 1L }
        val dSelfFar = GlesDrawnObject(
            localId = selfFarAv.localId,
            signature = 1,
            faces = AvatarBodyMesh.FACES.map { makeBuffer(faceIndex = it.faceIndex, isRigged = false) },
            apps = List(AvatarBodyMesh.FACES.size) { null },
            ownsFaces = false,
            ownerAvatarLocalId = selfFarAv.localId,
            isGpuSkinned = false,
            isSelfAvatar = true,
            geometryKind = "AvatarBody",
        ).apply { appliedPoseRevision = 1L }
        val dFirstBindFar = makeGpuSkinnedAvatarDrawn(firstBindFarAv.localId) // appliedPoseRevision == -1L

        val drawn = mapOf(
            cpuNearAv.localId to dCpuNear,
            cpuMidAv.localId to dCpuMid,
            gpuMidAv.localId to dGpuMid,
            gpuFarAv.localId to dGpuFar,
            selfFarAv.localId to dSelfFar,
            firstBindFarAv.localId to dFirstBindFar,
        )

        listOf(cpuNearAv, cpuMidAv, gpuMidAv, gpuFarAv, selfFarAv, firstBindFarAv).forEach { av ->
            tracker.stateFor(av.localId)!!.poseRevision = 2L
        }

        val gpuReskinned = mutableSetOf<Long>()
        val cpuReskinned = mutableSetOf<Long>()
        val cpuFaceToLocalId = mapOf(
            dCpuNear.faces[0] to cpuNearAv.localId,
            dCpuMid.faces[0] to cpuMidAv.localId,
            dSelfFar.faces[0] to selfFarAv.localId,
        )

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
                gpuReskinned += d.localId
                false
            },
            updateStaticVertices = { buf, _ ->
                cpuFaceToLocalId[buf]?.let { cpuReskinned += it }
            },
            camPos = floatArrayOf(0f, 0f, 25f),
            maxSkinDistance = GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_SKIN_DISTANCE,
            maxGpuSkinDistance = GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_GPU_SKIN_DISTANCE,
        )

        assertTrue("CPU avatar body within 48m must reskin", cpuNearAv.localId in cpuReskinned)
        assertFalse("CPU avatar body beyond 48m (70m) must skip reskin", cpuMidAv.localId in cpuReskinned)
        assertEquals("Skipped CPU avatar must keep old appliedPoseRevision", 1L, dCpuMid.appliedPoseRevision)

        assertTrue("GPU avatar body within 96m (70m) must reskin", gpuMidAv.localId in gpuReskinned)
        assertFalse("GPU avatar body beyond 96m (120m) must skip reskin", gpuFarAv.localId in gpuReskinned)
        assertEquals("Skipped GPU avatar must keep old appliedPoseRevision", 1L, dGpuFar.appliedPoseRevision)

        assertTrue("Self avatar beyond 96m must still reskin", selfFarAv.localId in cpuReskinned)
        assertEquals(2L, dSelfFar.appliedPoseRevision)

        assertTrue("Initial bind (appliedPoseRevision == -1L) must run even beyond 96m", firstBindFarAv.localId in gpuReskinned)
        assertEquals(2L, dFirstBindFar.appliedPoseRevision)

        // Move distant avatars back into skinning range: both must reskin immediately without another poseRevision bump.
        gpuReskinned.clear()
        cpuReskinned.clear()
        scene.putForTest(makeAvatarObject(localId = cpuMidAv.localId, pos = Vec3(20f, 0f, 25f)))
        scene.putForTest(makeAvatarObject(localId = gpuFarAv.localId, pos = Vec3(80f, 0f, 25f)))

        GlesWorldRenderer.GlesDynamicGeometryStepper.step(
            drawn = drawn,
            animatedDrawnIds = drawn.keys,
            flexDrawnIds = emptySet(),
            scene = scene,
            avatarTracker = tracker,
            dt = 0.016f,
            nowNanos = 1_032_000_000L,
            elapsedSeconds = 0.032f,
            updateObjectTransform = { _, _, _, _, _, _ -> },
            updateRiggedPose = { d, _, _, _ ->
                gpuReskinned += d.localId
                false
            },
            updateStaticVertices = { buf, _ ->
                cpuFaceToLocalId[buf]?.let { cpuReskinned += it }
            },
            camPos = floatArrayOf(0f, 0f, 25f),
            maxSkinDistance = GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_SKIN_DISTANCE,
            maxGpuSkinDistance = GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_GPU_SKIN_DISTANCE,
        )

        assertTrue("CPU avatar returning within 48m must reskin immediately", cpuMidAv.localId in cpuReskinned)
        assertEquals(2L, dCpuMid.appliedPoseRevision)
        assertTrue("GPU avatar returning within 96m must reskin immediately", gpuFarAv.localId in gpuReskinned)
        assertEquals(2L, dGpuFar.appliedPoseRevision)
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

    @Test
    fun attachmentWorldTransformIntoMatchesAllocationPathWithinTolerance() {
        val scene = SceneStore()
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val avatar = makeAvatarObject(localId = 10L, pos = Vec3(128.5f, 132.25f, 26.75f)).copy(
            rotation = Quat.fromEulerDegrees(12f, -18f, 73f),
        )
        val attachRoot = SimObject(
            localId = 20L,
            fullId = UUID(0x5000L, 20L),
            parentId = avatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 5, // Left Hand
            position = Vec3(0.12f, -0.08f, 0.21f),
            rotation = Quat.fromEulerDegrees(15f, 30f, -45f),
            scale = Vec3(0.35f, 0.4f, 0.5f),
        )
        val midChild = SimObject(
            localId = 21L,
            fullId = UUID(0x5000L, 21L),
            parentId = attachRoot.localId,
            pcode = PCode.PRIM,
            position = Vec3(-0.07f, 0.14f, 0.05f),
            rotation = Quat.fromEulerDegrees(-22f, 11f, 64f),
            scale = Vec3(0.25f, 0.3f, 0.2f),
        )
        val leafChild = SimObject(
            localId = 22L,
            fullId = UUID(0x5000L, 22L),
            parentId = midChild.localId,
            pcode = PCode.PRIM,
            position = Vec3(0.09f, -0.06f, 0.18f),
            rotation = Quat.fromEulerDegrees(40f, -25f, 19f),
            scale = Vec3(0.15f, 0.22f, 0.33f),
        )
        val orphanChild = SimObject(
            localId = 23L,
            fullId = UUID(0x5000L, 23L),
            parentId = 99999L,
            pcode = PCode.PRIM,
            position = Vec3(0.1f, 0.2f, 0.3f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.5f, 0.5f),
        )
        listOf(avatar, attachRoot, midChild, leafChild, orphanChild).forEach { scene.putForTest(it) }
        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(128f, 125f, 26f),
        )
        tracker.stateFor(avatar.localId)!!.pose = AvatarRig.computePose(
            avatar.scale.z,
            motion = AvatarMotionPose.WALK,
            phaseSeconds = 0.42f,
        )

        val scratch = SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch()

        fun assertParity(member: SimObject, isRigged: Boolean, isAnimesh: Boolean) {
            val expected = tracker.attachmentWorldTransform(
                avatar = avatar,
                avatarWorldPos = avatar.position,
                avatarWorldRot = avatar.rotation,
                attachRoot = attachRoot,
                member = member,
                scene = scene,
                isRigged = isRigged,
                isAnimesh = isAnimesh,
            )!!
            val ok = tracker.attachmentWorldTransformInto(
                avatar = avatar,
                avatarWorldPos = avatar.position,
                avatarWorldRot = avatar.rotation,
                attachRoot = attachRoot,
                member = member,
                scene = scene,
                isRigged = isRigged,
                out = scratch,
                isAnimesh = isAnimesh,
            )
            assertTrue("Expected attachmentWorldTransformInto to succeed", ok)
            assertEquals(expected.first.x, scratch.px, 1e-5f)
            assertEquals(expected.first.y, scratch.py, 1e-5f)
            assertEquals(expected.first.z, scratch.pz, 1e-5f)
            assertEquals(expected.second.x, scratch.qx, 1e-5f)
            assertEquals(expected.second.y, scratch.qy, 1e-5f)
            assertEquals(expected.second.z, scratch.qz, 1e-5f)
            assertEquals(expected.second.w, scratch.qw, 1e-5f)
            assertEquals(expected.third.x, scratch.sx, 1e-5f)
            assertEquals(expected.third.y, scratch.sy, 1e-5f)
            assertEquals(expected.third.z, scratch.sz, 1e-5f)
        }

        // 1. Rigged attachment
        assertParity(attachRoot, isRigged = true, isAnimesh = false)
        // 2. Rigid root attachment
        assertParity(attachRoot, isRigged = false, isAnimesh = false)
        // 3. Rigid multi-hop linkset child attachment
        assertParity(leafChild, isRigged = false, isAnimesh = false)
        // 4. Attached Animesh prim
        assertParity(leafChild, isRigged = false, isAnimesh = true)

        // 5. Orphan child returns false without mutating scratch outputs
        val savedPx = scratch.px
        val savedPy = scratch.py
        val savedPz = scratch.pz
        val savedQw = scratch.qw
        assertFalse(
            tracker.attachmentWorldTransformInto(
                avatar = avatar,
                avatarWorldPos = avatar.position,
                avatarWorldRot = avatar.rotation,
                attachRoot = attachRoot,
                member = orphanChild,
                scene = scene,
                isRigged = false,
                out = scratch,
                isAnimesh = false,
            ),
        )
        assertEquals(savedPx, scratch.px, 0f)
        assertEquals(savedPy, scratch.py, 0f)
        assertEquals(savedPz, scratch.pz, 0f)
        assertEquals(savedQw, scratch.qw, 0f)
    }

    @Test
    fun glesDynamicGeometryStepperCachesOwnerAndGatesUnchangedAttachments() {
        var nowNanos = 1_000_000_000L
        val scene = SceneStore(clockNanos = { nowNanos })
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val ownerCache = SharedAvatarPoseCoordinator.OwnerTransformCache()
        val attachmentScratch = SharedAvatarPoseCoordinator.AttachmentWorldTransformScratch()
        val txScratch = FloatArray(16)

        val avatar = makeAvatarObject(localId = 10L, pos = Vec3(128f, 128f, 25f))
        val rigidRoot = SimObject(
            localId = 20L,
            fullId = UUID(0x6000L, 20L),
            parentId = avatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 1, // Chest
            position = Vec3(0.1f, 0.2f, 0.05f),
            rotation = Quat.fromEulerDegrees(5f, 10f, 15f),
            scale = Vec3(0.4f, 0.4f, 0.4f),
        )
        val rigidChild = SimObject(
            localId = 21L,
            fullId = UUID(0x6000L, 21L),
            parentId = rigidRoot.localId,
            pcode = PCode.PRIM,
            position = Vec3(0.05f, -0.03f, 0.1f),
            rotation = Quat.fromEulerDegrees(0f, 20f, 0f),
            scale = Vec3(0.2f, 0.2f, 0.2f),
        )
        val riggedAttach = SimObject(
            localId = 22L,
            fullId = UUID(0x6000L, 22L),
            parentId = avatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 10, // Pelvis
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
        )
        val animeshAttach = SimObject(
            localId = 23L,
            fullId = UUID(0x6000L, 23L),
            parentId = avatar.localId,
            pcode = PCode.PRIM,
            attachmentPoint = 2, // Skull
            position = Vec3(0f, 0.15f, 0.25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.6f, 0.6f, 0.6f),
            isAnimesh = true,
        )
        listOf(avatar, rigidRoot, rigidChild, riggedAttach, animeshAttach).forEach { scene.putForTest(it) }
        tracker.updatePoses(
            scene = scene,
            dt = 0.016f,
            nowNanos = 1_000_000_000L,
            ownAvatarId = null,
            cameraPos = Vec3(128f, 120f, 25f),
        )

        val dAvatar = makeGpuSkinnedAvatarDrawn(avatar.localId)
        val dRigidRoot = GlesDrawnObject(
            localId = rigidRoot.localId,
            signature = 1,
            faces = listOf(makeBuffer()),
            apps = listOf(null),
            ownerAvatarLocalId = avatar.localId,
            isBodyAttachment = true,
            isRiggedAttachment = false,
        )
        val dRigidChild = GlesDrawnObject(
            localId = rigidChild.localId,
            signature = 1,
            faces = listOf(makeBuffer()),
            apps = listOf(null),
            ownerAvatarLocalId = avatar.localId,
            isBodyAttachment = true,
            isRiggedAttachment = false,
        )
        val dRigged = GlesDrawnObject(
            localId = riggedAttach.localId,
            signature = 1,
            faces = listOf(makeBuffer(isRigged = true)),
            apps = listOf(null),
            ownerAvatarLocalId = avatar.localId,
            isBodyAttachment = true,
            isRiggedAttachment = true,
            isGpuSkinned = true,
            riggedSkin = AvatarBodyMesh.SKIN,
        )
        val dAnimesh = GlesDrawnObject(
            localId = animeshAttach.localId,
            signature = 1,
            faces = listOf(makeBuffer(isRigged = true)),
            apps = listOf(null),
            ownerAvatarLocalId = avatar.localId,
            animeshRootLocalId = animeshAttach.localId,
            isBodyAttachment = true,
            isAnimesh = true,
            isGpuSkinned = true,
            riggedSkin = AvatarBodyMesh.SKIN,
        )
        val drawn = linkedMapOf(
            avatar.localId to dAvatar,
            rigidRoot.localId to dRigidRoot,
            rigidChild.localId to dRigidChild,
            riggedAttach.localId to dRigged,
            animeshAttach.localId to dAnimesh,
        )
        val transformCounts = HashMap<Long, Int>()
        val reskinCounts = HashMap<Long, Int>()

        fun runStep(frame: Long) {
            nowNanos = 1_000_000_000L + frame * 16_000_000L
            val _ = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
                drawn = drawn,
                animatedDrawnIds = drawn.keys,
                flexDrawnIds = emptySet(),
                scene = scene,
                avatarTracker = tracker,
                dt = 0.016f,
                nowNanos = nowNanos,
                elapsedSeconds = frame * 0.016f,
                updateObjectTransform = { d, o, pos, rot, ownerAv, attachRoot ->
                    transformCounts[d.localId] = (transformCounts[d.localId] ?: 0) + 1
                    updateGlesObjectTransform(
                        d = d,
                        o = o,
                        pos = pos,
                        rot = rot,
                        ownerAv = ownerAv,
                        attachRoot = attachRoot,
                        avatarTracker = tracker,
                        scene = scene,
                        attachmentScratch = attachmentScratch,
                        txScratch = txScratch,
                    )
                },
                updateRiggedPose = { d, _, _, _ ->
                    reskinCounts[d.localId] = (reskinCounts[d.localId] ?: 0) + 1
                    false
                },
                updateStaticVertices = { _, _ -> },
                camPos = floatArrayOf(128f, 120f, 25f),
                ownerTransformCache = ownerCache,
            )
        }

        // Frame 1: initial transform application for all attachments.
        runStep(1L)
        assertEquals(1, transformCounts[rigidRoot.localId])
        assertEquals(1, transformCounts[rigidChild.localId])
        assertEquals(1, transformCounts[riggedAttach.localId])
        assertEquals(1, transformCounts[animeshAttach.localId])

        // Frames 2..5: stationary & pose-throttled avatar must skip all attachment transform updates.
        val posRefBefore = dRigidRoot.worldCenterPos
        for (f in 2L..5L) {
            runStep(f)
        }
        assertEquals(1, transformCounts[rigidRoot.localId])
        assertEquals(1, transformCounts[rigidChild.localId])
        assertEquals(1, transformCounts[riggedAttach.localId])
        assertEquals(1, transformCounts[animeshAttach.localId])
        assertSame(posRefBefore, dRigidRoot.worldCenterPos)

        // Advance poseRevision: rigid attachments + attached Animesh must recompute;
        // rigged attachment skips transform rebuild (uses avatar root) but still reskins!
        val riggedReskinsBefore = reskinCounts[riggedAttach.localId] ?: 0
        val avState = tracker.stateFor(avatar.localId)!!
        avState.pose = AvatarRig.computePose(avatar.scale.z, motion = AvatarMotionPose.WALK, phaseSeconds = 0.5f)
        avState.poseRevision += 1L
        runStep(6L)
        assertEquals(2, transformCounts[rigidRoot.localId])
        assertEquals(2, transformCounts[rigidChild.localId])
        assertEquals(1, transformCounts[riggedAttach.localId])
        assertEquals(2, transformCounts[animeshAttach.localId])
        assertEquals(riggedReskinsBefore + 1, reskinCounts[riggedAttach.localId])

        // Move owner avatar: ALL attachments (including rigged) must invalidate and recompute.
        scene.putForTest(avatar.copy(position = Vec3(138f, 128f, 25f)))
        runStep(7L)
        assertEquals(3, transformCounts[rigidRoot.localId])
        assertEquals(3, transformCounts[rigidChild.localId])
        assertEquals(2, transformCounts[riggedAttach.localId])
        assertEquals(3, transformCounts[animeshAttach.localId])

        // Change attachmentPoint on rigidRoot: rigidRoot and its child must invalidate; others skip.
        val movedSlotRoot = rigidRoot.copy(attachmentPoint = 5)
        scene.putForTest(movedSlotRoot)
        runStep(8L)
        assertEquals(4, transformCounts[rigidRoot.localId])
        assertEquals(4, transformCounts[rigidChild.localId])
        assertEquals(2, transformCounts[riggedAttach.localId])
        assertEquals(3, transformCounts[animeshAttach.localId])

        // Edit linkset parent local position: rigidRoot and its child must invalidate; others skip.
        scene.putForTest(movedSlotRoot.copy(position = Vec3(0.35f, 0.2f, 0.05f)))
        runStep(9L)
        assertEquals(5, transformCounts[rigidRoot.localId])
        assertEquals(5, transformCounts[rigidChild.localId])
        assertEquals(2, transformCounts[riggedAttach.localId])
        assertEquals(3, transformCounts[animeshAttach.localId])

        // Direct updateGlesObjectTransform call with unchanged matrix skips Vec3 reallocation.
        val unchangedPosRef = dAvatar.worldCenterPos
        updateGlesObjectTransform(
            d = dAvatar,
            o = scene.get(avatar.localId)!!,
            pos = Vec3(138f, 128f, 25f),
            rot = avatar.rotation,
            ownerAv = null,
            attachRoot = null,
            avatarTracker = tracker,
            scene = scene,
            attachmentScratch = attachmentScratch,
            txScratch = txScratch,
        )
        assertSame(unchangedPosRef, dAvatar.worldCenterPos)

        // External transform overwrite (e.g., syncSceneObjects / patchMovedDrawnTransforms) must
        // invalidate appliedAttachmentTransformSignature so the next stepper frame restores it.
        val sigBeforeExternalWrite = dRigidRoot.appliedAttachmentTransformSignature
        assertTrue(sigBeforeExternalWrite != SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE)
        val savedTx = dRigidRoot.tx.copyOf()
        updateGlesObjectTransform(
            d = dRigidRoot,
            o = scene.get(rigidRoot.localId)!!,
            pos = Vec3(50f, 60f, 70f),
            rot = Quat.IDENTITY,
            ownerAv = null,
            attachRoot = null,
            avatarTracker = tracker,
            scene = scene,
            attachmentScratch = attachmentScratch,
            txScratch = txScratch,
        )
        assertEquals(
            SharedAvatarPoseCoordinator.INVALID_ATTACHMENT_TRANSFORM_SIGNATURE,
            dRigidRoot.appliedAttachmentTransformSignature,
        )
        assertTrue(!savedTx.contentEquals(dRigidRoot.tx))

        // Next stepper frame with unchanged avatar/attachment inputs must recompute and restore d.tx.
        runStep(10L)
        assertEquals(6, transformCounts[rigidRoot.localId])
        assertEquals(sigBeforeExternalWrite, dRigidRoot.appliedAttachmentTransformSignature)
        assertTrue(savedTx.contentEquals(dRigidRoot.tx))

        // Unchanged transform write must not invalidate appliedAttachmentTransformSignature.
        updateGlesObjectTransform(
            d = dRigidRoot,
            o = scene.get(rigidRoot.localId)!!,
            pos = dRigidRoot.worldCenterPos,
            rot = dRigidRoot.worldCenterRot,
            ownerAv = null,
            attachRoot = null,
            avatarTracker = tracker,
            scene = scene,
            attachmentScratch = attachmentScratch,
            txScratch = txScratch,
        )
        assertEquals(sigBeforeExternalWrite, dRigidRoot.appliedAttachmentTransformSignature)
    }

    @Test
    fun `updateGlesRiggedPoseInPlace invokes flattenBonePalette at most once on CPU-only and mixed rigged objects`() {
        val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
        val skin = AvatarBodyMesh.SKIN
        val rawFaces = AvatarBodyMesh.FACES
        val pose1 = AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = 0.2f)
        val pose2 = AvatarRig.computePose(1.8f, motion = AvatarMotionPose.WALK, phaseSeconds = 0.6f)
        val cpuScratch = MeshSkinner.CpuSkinScratch()
        val boundsScratch = FloatArray(MeshSkinner.POSED_BOUNDS_SCRATCH_SIZE)

        // 1. CPU-only rigged object with jointBounds and rawFaces: flattenBonePalette called once per pose update.
        val cpuBufs = rawFaces.map { makeBuffer(faceIndex = it.faceIndex, isRigged = false) }
        val cpuOnly = GlesDrawnObject(
            localId = 700L,
            signature = 1,
            faces = cpuBufs,
            apps = List(cpuBufs.size) { null },
            isGpuSkinned = false,
            riggedSkin = skin,
            jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
            geometryKind = "Mesh",
        )

        var flattenCalls = 0
        var rawUploads = 0
        var legacyUploads = 0
        val countingFlatten: (app.linkpoint.core.scene.LlMesh.MeshSkin, app.linkpoint.core.scene.AvatarPose, FloatArray?) -> FloatArray =
            { s, p, prev ->
                flattenCalls++
                tracker.flattenBonePalette(s, p, prev)
            }
        val rawUploader = GlesWorldRenderer.GlesDynamicGeometryStepper.FlexiVertexUploader { _, vertexCount, _, _, _, _ ->
            assertTrue(vertexCount > 0)
            rawUploads++
        }

        assertFalse(
            updateGlesRiggedPoseInPlace(
                d = cpuOnly,
                skin = skin,
                pose = pose1,
                rawFaces = rawFaces,
                flattenBonePalette = countingFlatten,
                boundsScratch = boundsScratch,
                updateStaticVertices = { _, _ -> legacyUploads++ },
                cpuSkinScratch = cpuScratch,
                updateStaticVerticesRaw = rawUploader,
            ),
        )
        assertEquals("CPU-only pose update must call flattenBonePalette exactly once", 1, flattenCalls)
        assertEquals(rawFaces.size, rawUploads)
        assertEquals(0, legacyUploads)

        val boneScratchRef = cpuOnly.boneScratch!!
        val posScratchRef = cpuScratch.positions
        val nrmScratchRef = cpuScratch.normals
        val nrmMatScratchRef = cpuScratch.normalMatrices

        flattenCalls = 0
        rawUploads = 0
        assertFalse(
            updateGlesRiggedPoseInPlace(
                d = cpuOnly,
                skin = skin,
                pose = pose2,
                rawFaces = rawFaces,
                flattenBonePalette = countingFlatten,
                boundsScratch = boundsScratch,
                updateStaticVertices = { _, _ -> legacyUploads++ },
                cpuSkinScratch = cpuScratch,
                updateStaticVerticesRaw = rawUploader,
            ),
        )
        assertEquals("Second CPU-only pose update must call flattenBonePalette once", 1, flattenCalls)
        assertEquals(rawFaces.size, rawUploads)
        assertSame("boneScratch must be reused across CPU-only frames", boneScratchRef, cpuOnly.boneScratch)
        assertSame("cpuSkinScratch.positions must be reused", posScratchRef, cpuScratch.positions)
        assertSame("cpuSkinScratch.normals must be reused", nrmScratchRef, cpuScratch.normals)
        assertSame("cpuSkinScratch.normalMatrices must be reused", nrmMatScratchRef, cpuScratch.normalMatrices)

        // 2. CPU-only object with neither jointBounds nor rawFaces: 0 flattenBonePalette calls.
        val cpuEmpty = GlesDrawnObject(
            localId = 701L,
            signature = 1,
            faces = cpuBufs,
            apps = List(cpuBufs.size) { null },
            isGpuSkinned = false,
            jointBounds = null,
        )
        flattenCalls = 0
        assertFalse(
            updateGlesRiggedPoseInPlace(
                d = cpuEmpty,
                skin = skin,
                pose = pose1,
                rawFaces = null,
                flattenBonePalette = countingFlatten,
                boundsScratch = boundsScratch,
                updateStaticVertices = { _, _ -> legacyUploads++ },
                cpuSkinScratch = cpuScratch,
                updateStaticVerticesRaw = rawUploader,
            ),
        )
        assertEquals(0, flattenCalls)

        // 3. Mixed GPU + CPU rigged object (face 0 GPU-compacted, face 1 CPU fallback):
        // flattenBonePalette called once per pose update, zero copyOfRange or legacy allocations.
        val compacted0 = MeshSkinner.compactFaceJoints(rawFaces[0], skin.jointNames.size, 56)!!
        val mixedBufs = listOf(
            makeBuffer(faceIndex = rawFaces[0].faceIndex, isRigged = true),
            makeBuffer(faceIndex = rawFaces[1].faceIndex, isRigged = false),
        )
        val mixedObj = GlesDrawnObject(
            localId = 702L,
            signature = 1,
            faces = mixedBufs,
            apps = listOf(null, null),
            isGpuSkinned = true,
            boneCount = compacted0.boneCount,
            faceActiveJoints = listOf(compacted0.activeJointIndices, null),
            faceBoneCounts = intArrayOf(compacted0.boneCount, 0),
            jointBounds = AvatarBodyMesh.JOINT_BOUNDS,
            geometryKind = "Mesh",
        )
        val mixedRawFaces: List<app.linkpoint.core.scene.MeshFace?> = listOf(null, rawFaces[1])

        flattenCalls = 0
        rawUploads = 0
        assertTrue(
            "Initial mixed pose update allocates boneScratch/faceBoneScratch",
            updateGlesRiggedPoseInPlace(
                d = mixedObj,
                skin = skin,
                pose = pose1,
                rawFaces = mixedRawFaces,
                flattenBonePalette = countingFlatten,
                boundsScratch = boundsScratch,
                updateStaticVertices = { _, _ -> legacyUploads++ },
                cpuSkinScratch = cpuScratch,
                updateStaticVerticesRaw = rawUploader,
            ),
        )
        assertEquals("Mixed pose update must call flattenBonePalette exactly once", 1, flattenCalls)
        assertEquals("Only the CPU fallback face should upload static vertices", 1, rawUploads)
        assertEquals(0, legacyUploads)

        val mixedBoneRef = mixedObj.boneScratch!!
        val mixedFaceBoneRef = mixedObj.faceBoneScratch!![0]!!
        flattenCalls = 0
        rawUploads = 0
        assertFalse(
            "Steady-state mixed pose update must not reallocate scratch arrays",
            updateGlesRiggedPoseInPlace(
                d = mixedObj,
                skin = skin,
                pose = pose2,
                rawFaces = mixedRawFaces,
                flattenBonePalette = countingFlatten,
                boundsScratch = boundsScratch,
                updateStaticVertices = { _, _ -> legacyUploads++ },
                cpuSkinScratch = cpuScratch,
                updateStaticVerticesRaw = rawUploader,
            ),
        )
        assertEquals("Steady-state mixed pose update must call flattenBonePalette once", 1, flattenCalls)
        assertEquals(1, rawUploads)
        assertSame(mixedBoneRef, mixedObj.boneScratch)
        assertSame(mixedFaceBoneRef, mixedObj.faceBoneScratch!![0])
    }

    @Test
    fun glesResolveAvatarSkinDistancesRespectsTierBudgetBatterySaverDrawDistanceAndFloors() {
        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (budget in listOf(AdaptiveFrameGovernor.BudgetTier.FULL, AdaptiveFrameGovernor.BudgetTier.BALANCED)) {
                val normal = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
                    deviceTier = tier,
                    budgetTier = budget,
                    batterySaverEnabled = false,
                    drawDistanceMeters = 128f,
                )
                assertEquals(GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_SKIN_DISTANCE, normal.cpuDistanceMeters, 0.001f)
                assertEquals(GlesWorldRenderer.GlesDynamicGeometryStepper.AVATAR_GPU_SKIN_DISTANCE, normal.gpuDistanceMeters, 0.001f)
                assertEquals(48f, normal.activeDistanceMeters(gpuSkinningEnabled = false), 0.001f)
                assertEquals(96f, normal.activeDistanceMeters(gpuSkinningEnabled = true), 0.001f)
            }
        }

        val constrained = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = false,
            drawDistanceMeters = 128f,
        )
        assertEquals(36f, constrained.cpuDistanceMeters, 0.001f)
        assertEquals(72f, constrained.gpuDistanceMeters, 0.001f)

        val conserve = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = false,
            drawDistanceMeters = 128f,
        )
        assertEquals(36f, conserve.cpuDistanceMeters, 0.001f)
        assertEquals(72f, conserve.gpuDistanceMeters, 0.001f)

        val batterySaver = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = true,
            drawDistanceMeters = 128f,
        )
        assertEquals(31.2f, batterySaver.cpuDistanceMeters, 0.001f)
        assertEquals(62.4f, batterySaver.gpuDistanceMeters, 0.001f)

        // Stacked pressure respects 16m CPU / 24m GPU minimum floors when draw distance allows.
        val stacked = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = true,
            drawDistanceMeters = 128f,
        )
        assertEquals(48f * 0.75f * 0.75f * 0.65f, stacked.cpuDistanceMeters, 0.001f)
        assertEquals(96f * 0.75f * 0.75f * 0.65f, stacked.gpuDistanceMeters, 0.001f)
        assertTrue(stacked.cpuDistanceMeters >= WorldRenderOptimization.AVATAR_SKIN_MIN_CPU_DISTANCE_METERS)
        assertTrue(stacked.gpuDistanceMeters >= WorldRenderOptimization.AVATAR_SKIN_MIN_GPU_DISTANCE_METERS)

        // Short draw distance clamps GPU-only (64m), both (32m), and below-floor (12m).
        val draw64 = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = false,
            drawDistanceMeters = 64f,
        )
        assertEquals(48f, draw64.cpuDistanceMeters, 0.001f)
        assertEquals(64f, draw64.gpuDistanceMeters, 0.001f)

        val draw32 = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.STANDARD,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            batterySaverEnabled = false,
            drawDistanceMeters = 32f,
        )
        assertEquals(32f, draw32.cpuDistanceMeters, 0.001f)
        assertEquals(32f, draw32.gpuDistanceMeters, 0.001f)

        val draw12 = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
            deviceTier = DeviceTier.CONSTRAINED,
            budgetTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
            batterySaverEnabled = true,
            drawDistanceMeters = 12f,
        )
        assertEquals(12f, draw12.cpuDistanceMeters, 0.001f)
        assertEquals(12f, draw12.gpuDistanceMeters, 0.001f)
    }

    @Test
    fun glesDynamicGeometryStepperRespectsAdaptiveSkinDistancesForConstrainedConserveBatterySaverAndShortDraw() {
        data class Case(
            val label: String,
            val deviceTier: DeviceTier,
            val budgetTier: AdaptiveFrameGovernor.BudgetTier,
            val batterySaver: Boolean,
            val drawDistance: Float,
            val cpuInsideDist: Float,
            val cpuOutsideDist: Float,
            val gpuInsideDist: Float,
            val gpuOutsideDist: Float,
        )

        val cases = listOf(
            // CONSTRAINED: 36m CPU / 72m GPU
            Case("CONSTRAINED", DeviceTier.CONSTRAINED, AdaptiveFrameGovernor.BudgetTier.FULL, false, 128f, 34f, 40f, 70f, 80f),
            // CONSERVE: 36m CPU / 72m GPU
            Case("CONSERVE", DeviceTier.STANDARD, AdaptiveFrameGovernor.BudgetTier.CONSERVE, false, 128f, 34f, 40f, 70f, 80f),
            // Battery Saver: 31.2m CPU / 62.4m GPU
            Case("Battery Saver", DeviceTier.STANDARD, AdaptiveFrameGovernor.BudgetTier.FULL, true, 128f, 30f, 35f, 60f, 68f),
            // Short draw distance: 28m CPU / 28m GPU
            Case("Short draw 28m", DeviceTier.STANDARD, AdaptiveFrameGovernor.BudgetTier.FULL, false, 28f, 26f, 32f, 26f, 32f),
            // Stacked CONSTRAINED + CONSERVE + Battery Saver: 17.55m CPU / 35.1m GPU (above 16m / 24m floors)
            Case("Stacked floors", DeviceTier.CONSTRAINED, AdaptiveFrameGovernor.BudgetTier.CONSERVE, true, 128f, 16f, 20f, 24f, 40f),
        )

        for (c in cases) {
            val skinDistances = GlesWorldRenderer.GlesDynamicGeometryStepper.resolveAvatarSkinDistances(
                deviceTier = c.deviceTier,
                budgetTier = c.budgetTier,
                batterySaverEnabled = c.batterySaver,
                drawDistanceMeters = c.drawDistance,
            )

            val scene = SceneStore()
            val tracker = SharedAvatarPoseCoordinator(animFetcher = null)
            val cpuInsideAv = makeAvatarObject(localId = 1L, pos = Vec3(c.cpuInsideDist, 0f, 25f))
            val cpuOutsideAv = makeAvatarObject(localId = 2L, pos = Vec3(c.cpuOutsideDist, 0f, 25f))
            val gpuInsideAv = makeAvatarObject(localId = 3L, pos = Vec3(c.gpuInsideDist, 0f, 25f))
            val gpuOutsideAv = makeAvatarObject(localId = 4L, pos = Vec3(c.gpuOutsideDist, 0f, 25f))
            val selfFarAv = makeAvatarObject(localId = 5L, pos = Vec3(120f, 0f, 25f))
            val gpuOutsideAttach = SimObject(
                localId = 104L,
                fullId = UUID(0x7000L, 104L),
                parentId = gpuOutsideAv.localId,
                pcode = PCode.PRIM,
                attachmentPoint = 5,
            )
            listOf(cpuInsideAv, cpuOutsideAv, gpuInsideAv, gpuOutsideAv, selfFarAv, gpuOutsideAttach).forEach {
                scene.putForTest(it)
            }

            // Initial pose update so every avatar has an initial pose state.
            tracker.updatePoses(
                scene = scene,
                dt = 0.016f,
                nowNanos = 1_000_000_000L,
                ownAvatarId = selfFarAv.fullId,
                cameraPos = Vec3(0f, 0f, 25f),
                batterySaverEnabled = c.batterySaver,
                governorTier = c.budgetTier,
                maxSkinDistanceMeters = skinDistances.activeDistanceMeters(gpuSkinningEnabled = true),
            )

            val dCpuInside = makeCpuSkinnedAvatarDrawn(cpuInsideAv.localId).apply { appliedPoseRevision = 1L }
            val dCpuOutside = makeCpuSkinnedAvatarDrawn(cpuOutsideAv.localId).apply { appliedPoseRevision = 1L }
            val dGpuInside = makeGpuSkinnedAvatarDrawn(gpuInsideAv.localId).apply { appliedPoseRevision = 1L }
            val dGpuOutside = makeGpuSkinnedAvatarDrawn(gpuOutsideAv.localId).apply { appliedPoseRevision = 1L }
            val dSelfFar = GlesDrawnObject(
                localId = selfFarAv.localId,
                signature = 1,
                faces = AvatarBodyMesh.FACES.map { makeBuffer(faceIndex = it.faceIndex, isRigged = false) },
                apps = List(AvatarBodyMesh.FACES.size) { null },
                ownsFaces = false,
                ownerAvatarLocalId = selfFarAv.localId,
                isGpuSkinned = false,
                isSelfAvatar = true,
                geometryKind = "AvatarBody",
            ).apply { appliedPoseRevision = 1L }
            val dGpuOutsideAttach = GlesDrawnObject(
                localId = gpuOutsideAttach.localId,
                signature = 1,
                faces = listOf(makeBuffer(isRigged = true)),
                apps = listOf(null),
                ownsFaces = false,
                ownerAvatarLocalId = gpuOutsideAv.localId,
                isBodyAttachment = true,
                isRiggedAttachment = true,
                isGpuSkinned = true,
                riggedSkin = AvatarBodyMesh.SKIN,
            ).apply { appliedPoseRevision = 1L }

            val drawn = mapOf(
                cpuInsideAv.localId to dCpuInside,
                cpuOutsideAv.localId to dCpuOutside,
                gpuInsideAv.localId to dGpuInside,
                gpuOutsideAv.localId to dGpuOutside,
                selfFarAv.localId to dSelfFar,
                gpuOutsideAttach.localId to dGpuOutsideAttach,
            )

            listOf(cpuInsideAv, cpuOutsideAv, gpuInsideAv, gpuOutsideAv, selfFarAv).forEach { av ->
                tracker.stateFor(av.localId)!!.poseRevision = 2L
            }

            val gpuReskinned = mutableSetOf<Long>()
            val cpuReskinned = mutableSetOf<Long>()
            val cpuFaceToLocalId = mapOf(
                dCpuInside.faces[0] to cpuInsideAv.localId,
                dCpuOutside.faces[0] to cpuOutsideAv.localId,
                dSelfFar.faces[0] to selfFarAv.localId,
            )

            val _ = GlesWorldRenderer.GlesDynamicGeometryStepper.step(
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
                    gpuReskinned += d.localId
                    false
                },
                updateStaticVertices = { buf, _ ->
                    cpuFaceToLocalId[buf]?.let { cpuReskinned += it }
                },
                camPos = floatArrayOf(0f, 0f, 25f),
                maxSkinDistance = skinDistances.cpuDistanceMeters,
                maxGpuSkinDistance = skinDistances.gpuDistanceMeters,
            )

            assertTrue("${c.label}: CPU avatar inside cutoff (${c.cpuInsideDist}m) must reskin", cpuInsideAv.localId in cpuReskinned)
            assertFalse("${c.label}: CPU avatar outside cutoff (${c.cpuOutsideDist}m) must skip reskin", cpuOutsideAv.localId in cpuReskinned)
            assertTrue("${c.label}: GPU avatar inside cutoff (${c.gpuInsideDist}m) must reskin", gpuInsideAv.localId in gpuReskinned)
            assertFalse("${c.label}: GPU avatar outside cutoff (${c.gpuOutsideDist}m) must skip reskin", gpuOutsideAv.localId in gpuReskinned)
            assertFalse("${c.label}: GPU rigged attachment outside cutoff (${c.gpuOutsideDist}m) must skip reskin", gpuOutsideAttach.localId in gpuReskinned)
            assertTrue("${c.label}: Self avatar beyond cutoff must remain exempt and reskin", selfFarAv.localId in cpuReskinned)
        }
    }
}
