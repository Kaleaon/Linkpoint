package app.linkpoint.core

import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectSound
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleParams
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Ray3
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.SoundFlags
import app.linkpoint.core.scene.SpatialOctree
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SpatialOctreeAndSceneIndexTest {

    @Test
    fun `spatial octree inserts, updates across octants, queries frustum, handles overflow, and removes`() {
        val tree = SpatialOctree()
        tree.upsert(1L, 128f, 128f, 25f, 1.5f)
        tree.upsert(2L, 128f, 150f, 25f, 1.5f) // directly in front
        tree.upsert(3L, 128f, 80f, 25f, 1.5f) // behind camera
        tree.upsert(4L, 128f, 240f, 25f, 1.5f) // beyond 40m draw distance
        tree.upsert(5L, 5000f, 5000f, 5000f, 2f) // overflow extreme coords

        tree.upsert(6L, 128f, 95f, 25f, 1.5f) // second object behind camera within 45m

        assertEquals(6, tree.size)

        val culler = FrustumCuller.fromCamera(
            pose = CameraPose(
                eye = Vec3(128f, 120f, 25f),
                center = Vec3(128f, 150f, 25f),
                fovYDegrees = 60f,
            ),
            aspect = 1.5f,
            near = 0.1f,
            far = 45f,
        )

        val out = ArrayList<Long>()
        var culled = 0
        tree.query(128f, 120f, 25f, maxDistanceMeters = 45f, culler = culler, outIds = out) { culled += it }
        assertTrue(1L in out)
        assertTrue(2L in out)
        assertFalse(3L in out)
        assertFalse(4L in out)
        assertFalse(5L in out)
        assertFalse(6L in out)
        assertTrue(culled >= 2)

        // Move object 4 close into frustum and verify tree re-indexes cleanly
        tree.upsert(4L, 128f, 132f, 25f, 1.5f)
        out.clear()
        tree.query(128f, 120f, 25f, maxDistanceMeters = 45f, culler = culler, outIds = out)
        assertTrue(4L in out)

        // Move overflow object within region and remove it
        tree.upsert(5L, 128f, 135f, 25f, 2f)
        out.clear()
        tree.query(128f, 120f, 25f, maxDistanceMeters = 45f, culler = culler, outIds = out)
        assertTrue(5L in out)

        tree.remove(5L)
        assertEquals(5, tree.size)
        out.clear()
        tree.query(128f, 120f, 25f, maxDistanceMeters = 45f, culler = culler, outIds = out)
        assertFalse(5L in out)
    }

    @Test
    fun `spatial octree contains 512m sculpts inside root and prunes overflow by aggregate AABB`() {
        val tree = SpatialOctree()
        // 512m sculpt centered in-region (radius 256m -> [-128..384] XY, [-231..281] Z) fits inside expanded root.
        tree.upsert(101L, 128f, 128f, 25f, 256f)
        // Diagonal bounding sphere for a 512x512x512 sculpt (~443.4m radius) at region center also fits inside [-512..768].
        tree.upsert(102L, 128f, 128f, 25f, 443.5f)
        assertEquals("512m sculpts should stay in octree root instead of overflow", 0, tree.overflowCount)

        val culler = FrustumCuller.fromCamera(
            pose = CameraPose(
                eye = Vec3(128f, 120f, 25f),
                center = Vec3(128f, 160f, 25f),
                fovYDegrees = 60f,
            ),
            aspect = 1.5f,
            near = 0.1f,
            far = 128f,
        )
        val out = ArrayList<Long>()
        tree.query(128f, 120f, 25f, maxDistanceMeters = 128f, culler = culler, outIds = out)
        assertTrue(101L in out)
        assertTrue(102L in out)

        // Extreme out-of-root objects route to overflow and are pruned by aggregate AABB.
        tree.upsert(201L, 128f, -900f, 25f, 10f) // behind camera, outside root
        tree.upsert(202L, 128f, -950f, 25f, 10f) // behind camera, outside root
        assertEquals(2, tree.overflowCount)

        // 1) Distance pruning skips overflow when draw distance is smaller than distance to overflow AABB.
        out.clear()
        var culledByDistance = 0
        tree.query(128f, 120f, 25f, maxDistanceMeters = 128f, culler = culler, outIds = out) { culledByDistance += it }
        assertFalse(201L in out)
        assertFalse(202L in out)

        // 2) Frustum pruning skips overflow when within draw distance but outside frustum, reporting culled count.
        out.clear()
        var culledByFrustum = 0
        tree.query(128f, 120f, 25f, maxDistanceMeters = 1500f, culler = culler, outIds = out) { culledByFrustum += it }
        assertFalse(201L in out)
        assertFalse(202L in out)
        assertTrue("Expected overflow entries to be frustum-culled", culledByFrustum >= 2)

        // 3) Removing one overflow entry lazily recomputes overflow AABB and still finds remaining entry when looking at it.
        tree.remove(201L)
        assertEquals(1, tree.overflowCount)
        val backCuller = FrustumCuller.fromCamera(
            pose = CameraPose(
                eye = Vec3(128f, 120f, 25f),
                center = Vec3(128f, -1000f, 25f),
                fovYDegrees = 60f,
            ),
            aspect = 1.5f,
            near = 0.1f,
            far = 1500f,
        )
        out.clear()
        tree.query(128f, 120f, 25f, maxDistanceMeters = 1500f, culler = backCuller, outIds = out)
        assertFalse(201L in out)
        assertTrue(202L in out)
    }

    @Test
    fun `scene store maintains O(1) UUID lookup, typed buckets, attachment subtrees, and spatial queries`() {
        val store = SceneStore()
        val selfUuid = UUID.randomUUID()
        val lightUuid = UUID.randomUUID()

        val avatar = SimObject(
            localId = 100L,
            fullId = selfUuid,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.8f),
        )
        val hudRoot = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            parentId = 100L,
            attachmentPoint = AttachmentPoint.HUD_TOP,
            position = Vec3(0f, 0f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.2f, 0.2f, 0.2f),
        )
        val bodyAttachRoot = SimObject(
            localId = 102L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            parentId = 100L,
            attachmentPoint = 2, // Skull
            position = Vec3(0f, 0f, 0.1f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.25f, 0.25f, 0.25f),
        )
        val bodyAttachChild = SimObject(
            localId = 103L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            parentId = 102L,
            position = Vec3(0.05f, 0f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.1f, 0.1f, 0.1f),
        )
        val lightPrim = SimObject(
            localId = 200L,
            fullId = lightUuid,
            pcode = PCode.PRIM,
            position = Vec3(132f, 134f, 26f),
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
            light = LightParams(
                colorR = 1f,
                colorG = 0.8f,
                colorB = 0.6f,
                intensity = 1f,
                radius = 8f,
                falloff = 0.75f,
                cutoff = 0f,
            ),
        )
        val particleAnimesh = SimObject(
            localId = 300L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(128f, 145f, 26f),
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1.5f),
            sculpt = SculptInfo(assetId = UUID.randomUUID(), type = 5),
            isAnimesh = true,
            particles = ParticleParams(
                partFlags = 0L,
                pattern = ParticleParams.PATTERN_DROP,
                maxAge = 10f,
                startAge = 0f,
                innerAngle = 0f,
                outerAngle = 0.2f,
                burstRate = 0.1f,
                burstRadius = 0.1f,
                burstSpeedMin = 0.2f,
                burstSpeedMax = 0.5f,
                burstPartCount = 2,
                angularVelocity = Vec3.ZERO,
                partAcceleration = Vec3.ZERO,
                textureId = UUID(0L, 0L),
                targetId = UUID(0L, 0L),
                dataFlags = 0L,
                partMaxAge = 2f,
                startColor = floatArrayOf(1f, 1f, 1f, 1f),
                endColor = floatArrayOf(1f, 1f, 1f, 0f),
                startScaleX = 0.1f,
                startScaleY = 0.1f,
                endScaleX = 0.2f,
                endScaleY = 0.2f,
            ),
        )

        store.putForTest(avatar)
        store.putForTest(hudRoot)
        store.putForTest(bodyAttachRoot)
        store.putForTest(bodyAttachChild)
        store.putForTest(lightPrim)
        store.putForTest(particleAnimesh)

        assertEquals(100L, store.findByFullId(selfUuid)?.localId)
        assertEquals(200L, store.findByFullId(lightUuid)?.localId)
        assertEquals(listOf(100L), store.avatars().map { it.localId })
        assertEquals(listOf(200L), store.lightObjects().map { it.localId })
        assertEquals(listOf(300L), store.particleObjects().map { it.localId })
        assertEquals(listOf(300L), store.animeshObjects().map { it.localId })
        assertEquals(listOf(101L), store.wornHudCandidates(100L).map { it.localId })
        assertEquals(setOf(102L, 103L), store.bodyAttachmentsOf(100L).map { it.localId }.toSet())

        // Spatial query returns only world objects (not avatar / attachments) inside frustum
        val visibleWorld = ArrayList<SimObject>()
        store.queryVisibleWorldObjects(128f, 120f, 25f, 64f, culler = null, outObjects = visibleWorld)
        assertEquals(setOf(200L, 300L), visibleWorld.map { it.localId }.toSet())

        // Local update strips light from 200L -> removed from lightObjects bucket
        store.updateObjectLocal(200L) { it.copy(light = null) }
        assertTrue(store.lightObjects().isEmpty())

        store.clear()
        assertEquals(0, store.size)
        assertNull(store.findByFullId(selfUuid))
        assertTrue(store.avatars().isEmpty())
    }

    @Test
    fun `scene store maintains soundIds and fullId index across full updates, local edits, kills, UUID replacements, and clears`() {
        val store = SceneStore()
        val soundA = UUID.randomUUID()
        val soundB = UUID.randomUUID()
        val missingUuid = UUID.randomUUID()

        assertTrue(store.withSound().isEmpty())
        assertNull(store.findByFullId(missingUuid))

        // 1. Full ObjectUpdate packet with sound
        val full1 = ObjectSpec(
            localId = 10L,
            position = Vec3(128f, 128f, 25f),
            sound = ObjectSound(soundA, 0.8f, SoundFlags.LOOP, 15f),
        )
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(full1)))
        val obj10 = store.get(10L)
        assertNotNull(obj10)
        val uuid10 = obj10!!.fullId!!
        assertEquals(10L, store.findByFullId(uuid10)?.localId)
        assertEquals(listOf(10L), store.withSound().map { it.localId })
        assertNull(store.findByFullId(missingUuid))

        // 2. Full ObjectUpdate packet without sound
        val full2 = ObjectSpec(localId = 20L, position = Vec3(130f, 128f, 25f))
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(full2)))
        val uuid20 = store.get(20L)!!.fullId!!
        assertEquals(20L, store.findByFullId(uuid20)?.localId)
        assertEquals(listOf(10L), store.withSound().map { it.localId })

        // 3. Local edit adds sound to 20L and removes sound from 10L
        store.updateObjectLocal(20L) { it.copy(sound = ObjectSound(soundB, 1f, SoundFlags.LOOP, 10f)) }
        assertEquals(setOf(10L, 20L), store.withSound().map { it.localId }.toSet())
        store.updateObjectLocal(10L) { it.copy(sound = null) }
        assertEquals(listOf(20L), store.withSound().map { it.localId })

        // 4. UUID replacement on same localId (via updateObjectLocal and via putForTest)
        val replacedUuid20 = UUID.randomUUID()
        store.updateObjectLocal(20L) { it.copy(fullId = replacedUuid20) }
        assertNull("old UUID must be evicted on replacement", store.findByFullId(uuid20))
        assertEquals(20L, store.findByFullId(replacedUuid20)?.localId)
        assertEquals(listOf(20L), store.withSound().map { it.localId })

        val replacedUuid10 = UUID.randomUUID()
        store.putForTest(
            store.get(10L)!!.copy(
                fullId = replacedUuid10,
                sound = ObjectSound(soundA, 0.5f, SoundFlags.LOOP, 8f),
            ),
        )
        assertNull("old UUID must be evicted on putForTest replacement", store.findByFullId(uuid10))
        assertEquals(10L, store.findByFullId(replacedUuid10)?.localId)
        assertEquals(setOf(10L, 20L), store.withSound().map { it.localId }.toSet())

        // 5. Full update clearing sound on 10L
        val full10NoSound = ObjectSpec(localId = 10L, position = Vec3(128f, 128f, 25f), sound = null)
        store.process(Received(Msg.ObjectUpdate, ObjectPackets.full(full10NoSound)))
        assertNull("replaced UUID must be evicted when Full update restores original UUID", store.findByFullId(replacedUuid10))
        assertEquals(10L, store.findByFullId(uuid10)?.localId)
        assertEquals(listOf(20L), store.withSound().map { it.localId })

        // 6. KillObject removes object from both soundIds and fullIdToLocalId
        store.process(Received(Msg.KillObject, WireWriter().u8(1).u32(20L).toByteArray()))
        assertNull(store.get(20L))
        assertNull(store.findByFullId(replacedUuid20))
        assertTrue(store.withSound().isEmpty())

        // 7. Clear empties soundIds and fullIdToLocalId
        store.updateObjectLocal(10L) { it.copy(sound = ObjectSound(soundA, 1f, SoundFlags.LOOP, 5f)) }
        assertEquals(listOf(10L), store.withSound().map { it.localId })
        store.clear()
        assertTrue(store.withSound().isEmpty())
        assertNull(store.findByFullId(uuid10))
        assertNull(store.findByFullId(missingUuid))
    }

    @Test
    fun `j2k distance target dimension steps down cleanly and preserves close avatars`() {
        val nearAvatar = J2kHeader.recommendedTargetDimension(
            distanceMeters = 18f,
            boundingRadiusMeters = 0.8f,
            maxDimension = 512,
            discardBoost = 2,
            isAvatarOrAttachment = true,
        )
        assertEquals(512, nearAvatar)

        val closeProp = J2kHeader.recommendedTargetDimension(
            distanceMeters = 8f,
            boundingRadiusMeters = 1f,
            maxDimension = 512,
            discardBoost = 0,
            isAvatarOrAttachment = false,
        )
        assertEquals(512, closeProp)

        val midProp = J2kHeader.recommendedTargetDimension(
            distanceMeters = 30f,
            boundingRadiusMeters = 1f,
            maxDimension = 512,
            discardBoost = 0,
            isAvatarOrAttachment = false,
        )
        assertEquals(256, midProp)

        val farSmallUnderPressure = J2kHeader.recommendedTargetDimension(
            distanceMeters = 100f,
            boundingRadiusMeters = 1f,
            maxDimension = 512,
            discardBoost = 2,
            isAvatarOrAttachment = false,
        )
        assertTrue(farSmallUnderPressure <= 64)
    }

    @Test
    fun `rgb565 packing and gpu mip pyramid byte accounting match hardware mipmaps`() {
        val rgba = byteArrayOf(
            -1, 0, 0, -1, // pure red -> 0xF800
            0, -1, 0, -1, // pure green -> 0x07E0
            0, 0, -1, -1, // pure blue -> 0x001F
            -1, -1, -1, -1, // white -> 0xFFFF
        )
        val packed = TextureOps.packRgb565(rgba, pixelCount = 4)
        assertEquals(8, packed.size)
        fun u16(idx: Int) = (packed[idx * 2].toInt() and 0xFF) or ((packed[idx * 2 + 1].toInt() and 0xFF) shl 8)
        assertEquals(0xF800, u16(0))
        assertEquals(0x07E0, u16(1))
        assertEquals(0x001F, u16(2))
        assertEquals(0xFFFF, u16(3))

        // 4x4 texture with single CPU base level still accounts full 4x4 + 2x2 + 1x1 GPU pyramid = (16+4+1)*4 = 84 bytes
        val singleLevel = TextureData(4, 4, hasAlpha = false, levels = listOf(ByteArray(4 * 4 * 4)))
        assertEquals(3, singleLevel.expectedGpuMipLevels())
        assertEquals(84L, TextureEviction.gpuBytes(singleLevel))
    }

    @Test
    fun `spatial octree queryRay handles axis-aligned rays, distance bounds, interior origins, and pruning`() {
        val tree = SpatialOctree()
        tree.upsert(1L, 20f, 10f, 10f, 1.5f) // directly along +X from (0, 10, 10)
        tree.upsert(2L, 60f, 10f, 10f, 1.5f) // along +X, beyond maxDist=40
        tree.upsert(3L, -15f, 10f, 10f, 1.5f) // behind origin
        tree.upsert(4L, 20f, 30f, 10f, 1.5f) // off-axis
        tree.upsert(5L, 0.5f, 10f, 10f, 2f) // encloses origin (0, 10, 10), exits at t=2.5 >= minDist

        val out = ArrayList<Long>()
        // Axis-aligned ray along +X (dirY=0, dirZ=0) must not produce NaN or divide by zero.
        tree.queryRay(
            originX = 0f,
            originY = 10f,
            originZ = 10f,
            dirX = 1f,
            dirY = 0f,
            dirZ = 0f,
            minDist = 0.05f,
            maxDist = 40f,
            outIds = out,
        )
        assertEquals(setOf(1L, 5L), out.toSet())

        // High minDist excludes interior sphere 5L whose exit is at t=2.5.
        out.clear()
        tree.queryRay(
            originX = 0f,
            originY = 10f,
            originZ = 10f,
            dirX = 1f,
            dirY = 0f,
            dirZ = 0f,
            minDist = 5f,
            maxDist = 40f,
            outIds = out,
        )
        assertEquals(setOf(1L), out.toSet())

        // Larger maxDist reaches 2L as well.
        out.clear()
        tree.queryRay(
            originX = 0f,
            originY = 10f,
            originZ = 10f,
            dirX = 1f,
            dirY = 0f,
            dirZ = 0f,
            minDist = 0.05f,
            maxDist = 80f,
            outIds = out,
        )
        assertEquals(setOf(1L, 2L, 5L), out.toSet())

        // Dense scene pruning: populate 2,000 objects across region and verify ray returns only a small subset.
        val dense = SpatialOctree()
        for (i in 1..2_000) {
            val gx = ((i * 73) % 240) + 8f
            val gy = ((i * 137) % 240) + 8f
            val gz = 20f + ((i * 19) % 40)
            dense.upsert(i.toLong(), gx, gy, gz, 1.2f)
        }
        dense.upsert(9_999L, 128f, 150f, 30f, 1.5f)
        out.clear()
        dense.queryRay(
            originX = 128f,
            originY = 10f,
            originZ = 30f,
            dirX = 0f,
            dirY = 1f,
            dirZ = 0f,
            minDist = 0.05f,
            maxDist = 256f,
            outIds = out,
        )
        assertTrue("Target along ray must be returned", 9_999L in out)
        assertTrue("Ray query must prune >90% of dense octree (got ${out.size})", out.size < 200)
    }

    @Test
    fun `spatial octree queryRay traverses and prunes overflow bucket and recomputes dirty bounds`() {
        val tree = SpatialOctree()
        tree.upsert(301L, 128f, 128f, 5000f, 4f) // overflow high skybox
        tree.upsert(302L, 128f, -900f, 25f, 4f) // overflow negative Y
        assertEquals(2, tree.overflowCount)

        // Ray straight up hits 301L and skips 302L.
        val out = ArrayList<Long>()
        tree.queryRay(
            originX = 128f,
            originY = 128f,
            originZ = 4900f,
            dirX = 0f,
            dirY = 0f,
            dirZ = 1f,
            minDist = 0.05f,
            maxDist = 256f,
            outIds = out,
        )
        assertEquals(setOf(301L), out.toSet())

        // Ray missing the aggregate overflow AABB returns empty.
        out.clear()
        tree.queryRay(
            originX = 0f,
            originY = 0f,
            originZ = 25f,
            dirX = 1f,
            dirY = 0f,
            dirZ = 0f,
            minDist = 0.05f,
            maxDist = 256f,
            outIds = out,
        )
        assertTrue(out.isEmpty())

        // Remove 301L (marks overflowBoundsDirty) and verify remaining overflow entry 302L is still found.
        tree.remove(301L)
        assertEquals(1, tree.overflowCount)
        out.clear()
        tree.queryRay(
            originX = 128f,
            originY = -800f,
            originZ = 25f,
            dirX = 0f,
            dirY = -1f,
            dirZ = 0f,
            minDist = 0.05f,
            maxDist = 256f,
            outIds = out,
        )
        assertEquals(setOf(302L), out.toSet())
    }

    @Test
    fun `scene store queryPickCandidates combines octree ray hits with avatars, body attachments, and padded radii`() {
        val store = SceneStore()
        val avatar = SimObject(
            localId = 10L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = Vec3(50f, 50f, 25f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val bodyAttach = SimObject(
            localId = 11L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            parentId = 10L,
            attachmentPoint = 2, // Skull
            position = Vec3(0f, 0f, 0.1f),
            scale = Vec3(0.3f, 0.3f, 0.3f),
        )
        val hudAttach = SimObject(
            localId = 12L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            parentId = 10L,
            attachmentPoint = AttachmentPoint.HUD_TOP,
            position = Vec3(0f, 0f, 0f),
            scale = Vec3(0.2f, 0.2f, 0.2f),
        )
        val onRayPrim = SimObject(
            localId = 20L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(128f, 140f, 25f),
            scale = Vec3(2f, 2f, 2f),
        )
        val offRayPrim = SimObject(
            localId = 21L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(20f, 200f, 25f),
            scale = Vec3(2f, 2f, 2f),
        )
        // Sheared prim: scale (10,10,10) -> 0.5*len=8.66m, 0.65*len=11.26m; ray at x offset 10m hits padded radius.
        val shearedPrim = SimObject(
            localId = 22L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(138f, 160f, 25f),
            scale = Vec3(10f, 10f, 10f),
            params = PrimParams(shearX = 0.5f),
        )
        // Small-scale animesh: 0.5*len=0.35m, but animesh floor is 2.8m; ray at x offset 2.5m hits padded radius.
        val animeshObj = SimObject(
            localId = 23L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(130.5f, 175f, 25f),
            scale = Vec3(0.4f, 0.4f, 0.4f),
            sculpt = SculptInfo(assetId = UUID.randomUUID(), type = 5),
            isAnimesh = true,
        )

        listOf(avatar, bodyAttach, hudAttach, onRayPrim, offRayPrim, shearedPrim, animeshObj).forEach {
            store.putForTest(it)
        }

        val ray = Ray3(origin = Vec3(128f, 120f, 25f), dir = Vec3(0f, 1f, 0f))
        val candidates = store.queryPickCandidates(ray, minDistance = 0.05f, maxDistance = 128f)
        val ids = candidates.map { it.localId }.toSet()
        assertTrue(20L in ids)
        assertTrue("Sheared prim within 0.65f padded radius must be included", 22L in ids)
        assertTrue("Animesh within 2.8f floor radius must be included", 23L in ids)
        assertTrue("Avatar must be included", 10L in ids)
        assertTrue("Non-HUD body attachment must be included", 11L in ids)
        assertFalse("HUD attachment must be excluded", 12L in ids)
        assertFalse("Off-ray world prim must be pruned", 21L in ids)

        val ignoringSelf = store.queryPickCandidates(ray, minDistance = 0.05f, maxDistance = 128f, ignoreLocalId = 10L)
        val ignoredIds = ignoringSelf.map { it.localId }.toSet()
        assertFalse("Ignored avatar must be excluded", 10L in ignoredIds)
        assertFalse("Body attachments of ignored avatar must be excluded", 11L in ignoredIds)
        assertTrue(20L in ignoredIds)
    }
}
