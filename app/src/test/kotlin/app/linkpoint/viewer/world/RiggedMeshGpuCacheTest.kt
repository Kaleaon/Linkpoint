package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.world.shared.PackedFilamentMeshFace
import app.linkpoint.viewer.world.shared.PackedGlesMeshFace
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/**
 * Behavioral tests verifying cross-backend rigged mesh GPU caching:
 * - Identical keys share exact GPU buffer instances across avatars and rigged attachments.
 * - Distinct keys (lod, maxBoneIndex, maxBonesLimit, isEs3) remain isolated.
 * - Destroying one avatar (`ownsFaces = false`) preserves shared buffers for remaining avatars.
 * - Evicted buffers remain alive while referenced and are destroyed once the last avatar leaves.
 * - `trimMemory`, `evictAll` (GPU cache flush), `resize`, and region-change trim protect active
 *   avatars and rigged attachments.
 * - GLES compacted `faceActiveJoints` metadata stays synchronized with `riggedMeshCache` eviction.
 * - `SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID` and `consumeGeometryAfterGpuUpload`
 *   preserve backend-swap pinned packed slabs and only consume on cache miss after upload.
 */
class RiggedMeshGpuCacheTest {

    private class FakeGpuBuffer(
        val faceIndex: Int,
        val bytes: Long = 4096L,
    ) {
        var destroyCount: Int = 0
            private set

        fun destroy() {
            destroyCount++
        }
    }

    private data class FakeDrawnAvatar(
        val localId: Long,
        val faces: List<FakeGpuBuffer>,
        val ownsFaces: Boolean,
    )

    private fun destroyDrawn(d: FakeDrawnAvatar) {
        if (d.ownsFaces) {
            for (f in d.faces) f.destroy()
        }
    }

    private fun collectActive(drawn: Collection<FakeDrawnAvatar>): Set<FakeGpuBuffer> {
        val active: MutableSet<FakeGpuBuffer> = Collections.newSetFromMap(IdentityHashMap())
        for (d in drawn) active.addAll(d.faces)
        return active
    }

    private fun minimalPackedFilamentFace(faceIndex: Int = 0): PackedFilamentMeshFace = PackedFilamentMeshFace(
        faceIndex = faceIndex,
        vertexCount = 3,
        indexCount = 3,
        isGpuSkinned = true,
        useUintIndices = false,
        vertexBuffer = ByteBuffer.allocateDirect(3 * Geometry.STRIDE).order(ByteOrder.nativeOrder()),
        skinBuffer = ByteBuffer.allocateDirect(3 * Geometry.SKIN_STRIDE).order(ByteOrder.nativeOrder()),
        indexBuffer = ByteBuffer.allocateDirect(3 * 2).order(ByteOrder.nativeOrder()),
        boundsCenter = floatArrayOf(0f, 0f, 0f),
        boundsHalfExtents = floatArrayOf(1f, 1f, 1f),
    )

    private fun minimalPackedGlesFace(faceIndex: Int = 0): PackedGlesMeshFace = PackedGlesMeshFace(
        faceIndex = faceIndex,
        vertexCount = 3,
        indexCount = 3,
        isRigged = true,
        useUintIndices = false,
        vertexBuffer = ByteBuffer.allocateDirect(3 * 48).order(ByteOrder.nativeOrder()),
        indexBuffer = ByteBuffer.allocateDirect(3 * 2).order(ByteOrder.nativeOrder()),
        boundsCenter = Vec3.ZERO,
        boundsHalfExtents = Vec3(1f, 1f, 1f),
    )

    @Test
    fun `spawning N identical GPU-skinned avatars or rigged attachments shares exact buffer instances and uploads once`() {
        val cache = BoundedGpuGeometryCache<RiggedMeshCacheKey, FakeGpuBuffer>(
            maxEntries = 16,
            maxEstimatedBytes = 1024L * 1024L,
            estimateFaceBytes = FakeGpuBuffer::bytes,
        )
        val meshAssetId = UUID.randomUUID()
        val key = RiggedMeshCacheKey(
            assetId = meshAssetId,
            lod = "high_lod",
            maxBoneIndex = 51,
            maxBonesLimit = 255,
        )

        var packAndUploadCount = 0
        val avatars = (1L..10L).map { localId ->
            val faces = cache.getOrPut(key) {
                packAndUploadCount++
                listOf(FakeGpuBuffer(0), FakeGpuBuffer(1))
            }!!
            FakeDrawnAvatar(localId = localId, faces = faces, ownsFaces = false)
        }

        assertEquals("Pack and upload must run only once while entry is resident", 1, packAndUploadCount)
        val firstFaces = avatars.first().faces
        for (avatar in avatars.drop(1)) {
            assertEquals(firstFaces.size, avatar.faces.size)
            for (i in firstFaces.indices) {
                assertSame("Shared rigged mesh must reuse exact GPU face instance", firstFaces[i], avatar.faces[i])
            }
        }
    }

    @Test
    fun `filament and GLES rigged cache keys distinguish lod, maxBoneIndex, maxBonesLimit, and isEs3`() {
        val assetId = UUID.randomUUID()
        val filamentCache = BoundedGpuGeometryCache<RiggedMeshCacheKey, FakeGpuBuffer>(
            maxEntries = 16,
            maxEstimatedBytes = 1024L * 1024L,
            estimateFaceBytes = FakeGpuBuffer::bytes,
        )
        val keyHigh = RiggedMeshCacheKey(assetId, "high_lod", maxBoneIndex = 25, maxBonesLimit = 255)
        val keyMed = RiggedMeshCacheKey(assetId, "medium_lod", maxBoneIndex = 25, maxBonesLimit = 255)
        val keyMoreBones = RiggedMeshCacheKey(assetId, "high_lod", maxBoneIndex = 51, maxBonesLimit = 255)
        val keyLowerCap = RiggedMeshCacheKey(assetId, "high_lod", maxBoneIndex = 25, maxBonesLimit = 64)

        val fHigh = filamentCache.getOrPut(keyHigh) { listOf(FakeGpuBuffer(0)) }!!
        val fMed = filamentCache.getOrPut(keyMed) { listOf(FakeGpuBuffer(0)) }!!
        val fMore = filamentCache.getOrPut(keyMoreBones) { listOf(FakeGpuBuffer(0)) }!!
        val fLower = filamentCache.getOrPut(keyLowerCap) { listOf(FakeGpuBuffer(0)) }!!

        assertEquals(4, filamentCache.size)
        assertNotSame(fHigh[0], fMed[0])
        assertNotSame(fHigh[0], fMore[0])
        assertNotSame(fHigh[0], fLower[0])

        val glesCache = BoundedGpuGeometryCache<GlesRiggedMeshCacheKey, FakeGpuBuffer>(
            maxEntries = 16,
            maxEstimatedBytes = 1024L * 1024L,
            estimateFaceBytes = FakeGpuBuffer::bytes,
        )
        val es3Key = GlesRiggedMeshCacheKey(assetId, "high_lod", maxBoneIndex = 25, maxBonesLimit = 64, isEs3 = true)
        val es2Key = GlesRiggedMeshCacheKey(assetId, "high_lod", maxBoneIndex = 25, maxBonesLimit = 64, isEs3 = false)

        val gEs3 = glesCache.getOrPut(es3Key) { listOf(FakeGpuBuffer(0)) }!!
        val gEs2 = glesCache.getOrPut(es2Key) { listOf(FakeGpuBuffer(0)) }!!

        assertEquals(2, glesCache.size)
        assertNotSame("ES3 and ES2 entries must not share GPU buffers", gEs3[0], gEs2[0])
        assertSame(gEs3[0], glesCache[es3Key]!![0])
    }

    @Test
    fun `destroying one avatar leaves shared buffers valid and destroying last avatar reclaims evicted entry`() {
        val cache = BoundedGpuGeometryCache<RiggedMeshCacheKey, FakeGpuBuffer>(
            maxEntries = 1,
            maxEstimatedBytes = 64L * 1024L,
            estimateFaceBytes = FakeGpuBuffer::bytes,
        )
        val keyA = RiggedMeshCacheKey(UUID.randomUUID(), "high_lod", maxBoneIndex = 30, maxBonesLimit = 255)
        val keyB = RiggedMeshCacheKey(UUID.randomUUID(), "high_lod", maxBoneIndex = 30, maxBonesLimit = 255)

        val drawn = HashMap<Long, FakeDrawnAvatar>()
        val facesA1 = cache.getOrPut(keyA) { listOf(FakeGpuBuffer(0), FakeGpuBuffer(1)) }!!
        val facesA2 = cache.getOrPut(keyA) { error("Must hit cache for second avatar") }!!
        drawn[1L] = FakeDrawnAvatar(1L, facesA1, ownsFaces = false)
        drawn[2L] = FakeDrawnAvatar(2L, facesA2, ownsFaces = false)

        // Evict keyA by inserting keyB (maxEntries = 1).
        val facesB = cache.getOrPut(keyB) { listOf(FakeGpuBuffer(0)) }!!
        drawn[3L] = FakeDrawnAvatar(3L, facesB, ownsFaces = false)
        assertNull("keyA must be evicted from LRU", cache[keyA])
        assertEquals(2, cache.pendingRetirementCount)

        // Destroying avatar 1 must NOT destroy shared faces because ownsFaces = false and avatar 2 still references them.
        destroyDrawn(drawn.remove(1L)!!)
        assertEquals(0, cache.sweepPending(collectActive(drawn.values)) { it.destroy() })
        assertEquals(0, facesA1[0].destroyCount)
        assertEquals(0, facesA1[1].destroyCount)
        assertEquals(2, cache.pendingRetirementCount)

        // Destroying the last avatar referencing keyA allows reclaimRetiredGeometry (sweepPending) to destroy both buffers once.
        destroyDrawn(drawn.remove(2L)!!)
        assertEquals(2, cache.sweepPending(collectActive(drawn.values)) { it.destroy() })
        assertEquals(1, facesA1[0].destroyCount)
        assertEquals(1, facesA1[1].destroyCount)
        assertEquals(0, cache.pendingRetirementCount)
        assertEquals(0, facesB[0].destroyCount)
    }

    @Test
    fun `trimMemory, GPU cache flush, budget resize, and region change never destroy buffers of active avatars`() {
        val cache = BoundedGpuGeometryCache<RiggedMeshCacheKey, FakeGpuBuffer>(
            maxEntries = 8,
            maxEstimatedBytes = 64L * 1024L,
            estimateFaceBytes = FakeGpuBuffer::bytes,
        )
        val avatarBodyKey = RiggedMeshCacheKey(
            assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
            lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
            maxBoneIndex = (AvatarBodyMesh.SKIN.jointNames.size - 1).coerceIn(0, 255),
            maxBonesLimit = 255,
        )
        val inactiveKey = RiggedMeshCacheKey(UUID.randomUUID(), "high_lod", maxBoneIndex = 20, maxBonesLimit = 255)

        val activeBodyFaces = cache.getOrPut(avatarBodyKey) { listOf(FakeGpuBuffer(0), FakeGpuBuffer(1)) }!!
        val inactiveFaces = cache.getOrPut(inactiveKey) { listOf(FakeGpuBuffer(0)) }!!
        val drawn = hashMapOf(1L to FakeDrawnAvatar(1L, activeBodyFaces, ownsFaces = false))

        // 1. Moderate trimMemory
        cache.trim(aggressive = false, activeFaces = collectActive(drawn.values))
        val _ = cache.sweepPending(collectActive(drawn.values)) { it.destroy() }
        assertTrue(activeBodyFaces.all { it.destroyCount == 0 })

        // 2. Aggressive trimMemory / region change
        cache.trim(aggressive = true, activeFaces = collectActive(drawn.values))
        val sweptAfterTrim = cache.sweepPending(collectActive(drawn.values)) { it.destroy() }
        assertEquals("Inactive entry must be destroyed on aggressive trim", 1, sweptAfterTrim)
        assertEquals(1, inactiveFaces[0].destroyCount)
        assertTrue("Active avatar body buffers must survive aggressive trim", activeBodyFaces.all { it.destroyCount == 0 })
        assertNotNull("Active entry should stay resident after aggressive trim", cache[avatarBodyKey])

        // 3. Budget resize down to 1 entry / tiny byte cap
        cache.resize(newMaxEntries = 1, newMaxEstimatedBytes = 1024L, activeFaces = collectActive(drawn.values))
        val _ = cache.sweepPending(collectActive(drawn.values)) { it.destroy() }
        assertTrue("Active avatar body buffers must survive budget resize", activeBodyFaces.all { it.destroyCount == 0 })

        // 4. GPU cache flush (evictAll + sweepPending while avatar body remains in drawn)
        cache.evictAll()
        val sweptDuringFlush = cache.sweepPending(collectActive(drawn.values)) { it.destroy() }
        assertEquals(0, sweptDuringFlush)
        assertTrue("Active avatar body buffers must survive GPU cache flush", activeBodyFaces.all { it.destroyCount == 0 })
        assertEquals(2, cache.pendingRetirementCount)

        // 5. Avatar leaves -> deferred buffers finally destroyed
        destroyDrawn(drawn.remove(1L)!!)
        assertEquals(2, cache.sweepPending(collectActive(drawn.values)) { it.destroy() })
        assertTrue(activeBodyFaces.all { it.destroyCount == 1 })
    }

    @Test
    fun `GLES compacted faceActiveJoints metadata stays synchronized with riggedMeshCache evictions`() {
        val compactedJoints = HashMap<GlesRiggedMeshCacheKey, List<IntArray?>>()
        val cache = BoundedGpuGeometryCache<GlesRiggedMeshCacheKey, FakeGpuBuffer>(
            maxEntries = 2,
            maxEstimatedBytes = 64L * 1024L,
            estimateFaceBytes = FakeGpuBuffer::bytes,
            onEvictKey = { val _ = compactedJoints.remove(it) },
        )
        val k1 = GlesRiggedMeshCacheKey(UUID.randomUUID(), "high_lod", 15, 64, isEs3 = true)
        val k2 = GlesRiggedMeshCacheKey(UUID.randomUUID(), "high_lod", 19, 64, isEs3 = true)
        val k3 = GlesRiggedMeshCacheKey(UUID.randomUUID(), "high_lod", 23, 64, isEs3 = true)

        cache[k1] = listOf(FakeGpuBuffer(0))
        compactedJoints[k1] = listOf(intArrayOf(0, 3, 7))
        cache[k2] = listOf(FakeGpuBuffer(0))
        compactedJoints[k2] = listOf(intArrayOf(1, 4, 9))

        assertArrayEquals(intArrayOf(0, 3, 7), compactedJoints[k1]!![0])
        assertEquals(2, compactedJoints.size)

        // Touch k1 so k2 becomes eldest; inserting k3 evicts k2 and removes k2's metadata.
        assertNotNull(cache[k1])
        cache[k3] = listOf(FakeGpuBuffer(0))
        compactedJoints[k3] = listOf(intArrayOf(2, 5, 8))

        assertNull("Evicted key k2 must be removed from compacted metadata map", compactedJoints[k2])
        assertNotNull(compactedJoints[k1])
        assertNotNull(compactedJoints[k3])
        assertEquals(2, compactedJoints.size)

        // evictAll clears all metadata too.
        cache.evictAll()
        assertTrue("evictAll must clear compacted metadata map", compactedJoints.isEmpty())
    }

    @Test
    fun `unified avatar body SharedGeometryKey reuses entry across backend swap pin and consumes only on cache miss`() {
        val pool = SharedRenderResourcePool()
        try {
            val maxIdx = (AvatarBodyMesh.SKIN.jointNames.size - 1).coerceIn(0, 255)
            val sharedKey = SharedGeometryKey.RiggedMesh(
                assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                maxBoneIndex = maxIdx,
                maxBonesLimit = 255,
            )

            // During backend swap pin, both Filament and GLES packed slabs coexist on the same entry.
            pool.beginBackendSwapPin()
            val filamentPacked = listOf(minimalPackedFilamentFace(0))
            val glesPacked = listOf(minimalPackedGlesFace(0))
            pool.attachFilamentPacked(sharedKey, AvatarBodyMesh.FACES, filamentPacked)
            pool.attachGlesPacked(sharedKey, AvatarBodyMesh.FACES, glesPacked)

            val entry = pool.getGeometry(sharedKey)
            assertNotNull(entry)
            assertNotNull("Filament packed slab must remain pinned", entry!!.currentFilamentPacked())
            assertNotNull("GLES packed slab must share the same SharedGeometryKey entry", entry.currentGlesPacked())

            // Calling consumeGeometryAfterGpuUpload while pinned must keep the entry intact.
            assertFalse(pool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false))
            assertNotNull(pool.getGeometry(sharedKey)?.currentFilamentPacked())

            // Unpin and simulate a riggedMeshCache miss consuming after upload vs a cache hit skipping consume.
            pool.endBackendSwapPin()
            val cache = BoundedGpuGeometryCache<RiggedMeshCacheKey, FakeGpuBuffer>(
                maxEntries = 4,
                maxEstimatedBytes = 64L * 1024L,
                estimateFaceBytes = FakeGpuBuffer::bytes,
            )
            val cacheKey = RiggedMeshCacheKey(
                assetId = sharedKey.assetId,
                lod = sharedKey.lod,
                maxBoneIndex = sharedKey.maxBoneIndex,
                maxBonesLimit = sharedKey.maxBonesLimit,
            )

            var consumeCalls = 0
            fun resolveRigged(): List<FakeGpuBuffer> = cache.getOrPut(cacheKey) {
                val uploaded = listOf(FakeGpuBuffer(0))
                consumeCalls++
                val _ = pool.consumeGeometryAfterGpuUpload(sharedKey, keepCpuFacesForSkinning = false)
                uploaded
            }!!

            val first = resolveRigged()
            val second = resolveRigged()
            assertSame(first[0], second[0])
            assertEquals("consumeGeometryAfterGpuUpload must only be called on cache miss", 1, consumeCalls)
            assertNull("Entry must be consumed after unpinned upload", pool.getGeometry(sharedKey))
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `MemoryBudgetProfile scales rigged mesh GPU cache limits for low-RAM devices`() {
        val mib = 1024L * 1024L
        val gib = 1024L * 1024L * 1024L
        val lowRamProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 192L * mib,
            totalDeviceRamBytes = 2L * gib,
            vramBudgetMb = 256,
            isLowRamDevice = true,
        )
        val highEndProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * mib,
            totalDeviceRamBytes = 8L * gib,
            vramBudgetMb = 256,
        )

        assertTrue(
            "Low-RAM rigged mesh byte cap must scale below default",
            lowRamProfile.gpuRiggedMeshCacheBytes < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES,
        )
        assertTrue(
            "Low-RAM rigged mesh entry cap must scale below default",
            lowRamProfile.gpuRiggedMeshCacheEntries < BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES,
        )
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_BYTES, highEndProfile.gpuRiggedMeshCacheBytes)
        assertEquals(BoundedGpuGeometryCache.DEFAULT_MAX_RIGGED_MESH_ENTRIES, highEndProfile.gpuRiggedMeshCacheEntries)
    }
}
