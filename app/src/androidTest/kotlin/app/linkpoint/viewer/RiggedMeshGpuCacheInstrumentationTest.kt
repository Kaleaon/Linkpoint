package app.linkpoint.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.linkpoint.core.scene.AvatarBodyMesh
import app.linkpoint.viewer.world.BoundedGpuGeometryCache
import app.linkpoint.viewer.world.Geometry
import app.linkpoint.viewer.world.GlesRiggedMeshCacheKey
import app.linkpoint.viewer.world.GpuFace
import app.linkpoint.viewer.world.RiggedMeshCacheKey
import app.linkpoint.viewer.world.gles.GlesContextManager
import app.linkpoint.viewer.world.gles.GlesGeometryBuilder
import app.linkpoint.viewer.world.gles.GlesMeshBuffer
import app.linkpoint.viewer.world.shared.SharedGeometryKey
import com.google.android.filament.Engine
import com.google.android.filament.Filament
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.IdentityHashMap

@RunWith(AndroidJUnit4::class)
class RiggedMeshGpuCacheInstrumentationTest {

    @Test
    fun filamentRiggedMeshCacheSharesGpuFacesAndDefersRetirementUntilLastAvatarLeaves() {
        Filament.init()
        val engine = runCatching { Engine.create() }.getOrNull()
        assumeTrue("Filament Engine unavailable on this device/emulator", engine != null)
        val nonNullEngine = engine!!
        try {
            val cache = BoundedGpuGeometryCache<RiggedMeshCacheKey, GpuFace>(
                maxEntries = 4,
                maxEstimatedBytes = 16L * 1024 * 1024,
                estimateFaceBytes = GpuFace::estimatedGpuBytes,
            )
            val maxIdx = (AvatarBodyMesh.SKIN.jointNames.size - 1).coerceIn(0, 255)
            val key = RiggedMeshCacheKey(
                assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                maxBoneIndex = maxIdx,
                maxBonesLimit = 255,
            )
            val sampleFace = AvatarBodyMesh.FACES.first()
            var packCount = 0
            var uploadCount = 0

            fun getOrUpload(): List<GpuFace> = cache.getOrPut(key) {
                packCount++
                val packed = Geometry.packRiggedFace(sampleFace, maxIdx)
                uploadCount++
                listOf(Geometry.uploadPacked(nonNullEngine, packed))
            }!!

            val avatar1Faces = getOrUpload()
            val avatar2Faces = getOrUpload()
            assertEquals("packRiggedFace must run only once while cached", 1, packCount)
            assertEquals("uploadPacked must run only once while cached", 1, uploadCount)
            assertSame("Both avatars must share the exact GpuFace instance", avatar1Faces[0], avatar2Faces[0])

            val active: MutableSet<GpuFace> = Collections.newSetFromMap(IdentityHashMap())
            active.addAll(avatar1Faces)

            // Evicting while avatar is active must not destroy the bound GpuFace.
            cache.evictAll()
            assertEquals(0, cache.sweepPending(active) { it.destroy(nonNullEngine) })
            assertEquals(1, cache.pendingRetirementCount)

            // Removing the last referencing avatar destroys the retired GpuFace on next sweep.
            active.clear()
            assertEquals(1, cache.sweepPending(active) { it.destroy(nonNullEngine) })
            assertEquals(0, cache.pendingRetirementCount)
        } finally {
            nonNullEngine.destroy()
        }
    }

    @Test
    fun glesRiggedMeshCacheSharesMeshBuffersAndDefersRetirementUntilLastAvatarLeaves() {
        val glContext = GlesContextManager()
        assumeTrue("GLES offscreen EGL context unavailable", glContext.initialize() && glContext.makeCurrentOffscreen())
        try {
            val cache = BoundedGpuGeometryCache<GlesRiggedMeshCacheKey, GlesMeshBuffer>(
                maxEntries = 4,
                maxEstimatedBytes = 16L * 1024 * 1024,
                estimateFaceBytes = GlesMeshBuffer::estimatedGpuBytes,
            )
            val maxIdx = (AvatarBodyMesh.SKIN.jointNames.size - 1).coerceIn(0, 255)
            val key = GlesRiggedMeshCacheKey(
                assetId = SharedGeometryKey.RiggedMesh.AVATAR_BODY_MESH_ASSET_ID,
                lod = SharedGeometryKey.RiggedMesh.AVATAR_BODY_LOD,
                maxBoneIndex = maxIdx,
                maxBonesLimit = 64,
                isEs3 = glContext.isEs3,
            )
            val sampleFace = AvatarBodyMesh.FACES.first()
            var uploadCount = 0

            fun getOrUpload(): List<GlesMeshBuffer> = cache.getOrPut(key) {
                uploadCount++
                listOfNotNull(GlesGeometryBuilder.uploadRigged(sampleFace, maxIdx, isEs3 = glContext.isEs3))
            }!!

            val avatar1Buffers = getOrUpload()
            val avatar2Buffers = getOrUpload()
            assertTrue("Expected at least one uploaded GLES rigged buffer", avatar1Buffers.isNotEmpty())
            assertEquals("GLES uploadRigged must run only once while cached", 1, uploadCount)
            assertNotNull(avatar2Buffers.firstOrNull())
            assertSame("Both avatars must share the exact GlesMeshBuffer instance", avatar1Buffers[0], avatar2Buffers[0])

            val active: MutableSet<GlesMeshBuffer> = Collections.newSetFromMap(IdentityHashMap())
            active.addAll(avatar1Buffers)

            cache.evictAll()
            assertEquals(0, cache.sweepPending(active) { it.destroy() })
            assertEquals(1, cache.pendingRetirementCount)

            active.clear()
            assertEquals(1, cache.sweepPending(active) { it.destroy() })
            assertEquals(0, cache.pendingRetirementCount)
        } finally {
            glContext.destroy()
        }
    }
}
