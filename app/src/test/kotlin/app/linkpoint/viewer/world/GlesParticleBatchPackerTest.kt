package app.linkpoint.viewer.world

import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.scene.BeaconClassifier
import app.linkpoint.core.scene.CategoryBeacon
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.world.gles.CATEGORY_BEACON_HEIGHT_METERS
import app.linkpoint.viewer.world.gles.GlesParticleBatchPacker
import app.linkpoint.viewer.world.gles.GlesParticleDrawSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Pure-Kotlin JVM unit tests for [GlesParticleBatchPacker] covering single orphaned VBO uploads,
 * multi-batch offset draw ranges, beacon appending, zero-sprite frames, capacity clamping, and
 * 16-bit index buffer generation.
 */
class GlesParticleBatchPackerTest {
    private class RecordingDrawSink : GlesParticleDrawSink {
        val events = mutableListOf<String>()
        var orphanCalls = 0
        var lastOrphanCapacityBytes = 0
        var uploadCalls = 0
        var lastUploadOffsetBytes = -1
        var lastUploadSizeBytes = -1
        val particleDraws = mutableListOf<ParticleDraw>()
        val beaconDraws = mutableListOf<BeaconDraw>()

        data class ParticleDraw(
            val textureId: UUID,
            val emissive: Boolean,
            val indexCount: Int,
            val indexByteOffset: Int,
        )

        data class BeaconDraw(
            val indexCount: Int,
            val indexByteOffset: Int,
        )

        override fun orphanVbo(capacityBytes: Int) {
            orphanCalls++
            lastOrphanCapacityBytes = capacityBytes
            events += "orphan:$capacityBytes"
        }

        override fun uploadVbo(
            offsetBytes: Int,
            sizeBytes: Int,
            data: ByteBuffer,
        ) {
            uploadCalls++
            lastUploadOffsetBytes = offsetBytes
            lastUploadSizeBytes = sizeBytes
            events += "upload:$offsetBytes:$sizeBytes"
        }

        override fun drawParticleBatch(
            textureId: UUID,
            emissive: Boolean,
            indexCount: Int,
            indexByteOffset: Int,
        ) {
            particleDraws += ParticleDraw(textureId, emissive, indexCount, indexByteOffset)
            events += "particles:$textureId:$emissive:$indexCount:$indexByteOffset"
        }

        override fun drawBeacons(
            indexCount: Int,
            indexByteOffset: Int,
        ) {
            beaconDraws += BeaconDraw(indexCount, indexByteOffset)
            events += "beacons:$indexCount:$indexByteOffset"
        }
    }

    private fun sprite(
        x: Float,
        y: Float = 2f,
        z: Float = 3f,
        sizeX: Float = 2f,
        sizeY: Float = 4f,
        r: Float = 0.5f,
        g: Float = 0.6f,
        b: Float = 0.7f,
        a: Float = 0.8f,
        glow: Float = 0f,
        emissive: Boolean = false,
        followVelocity: Boolean = false,
        vx: Float = 0f,
        vy: Float = 0f,
        vz: Float = 0f,
    ): ParticleSprite = ParticleSprite(
        x = x,
        y = y,
        z = z,
        sizeX = sizeX,
        sizeY = sizeY,
        r = r,
        g = g,
        b = b,
        a = a,
        glow = glow,
        emissive = emissive,
        followVelocity = followVelocity,
        vx = vx,
        vy = vy,
        vz = vz,
    )

    private fun categoryBeacon(
        id: Long,
        category: BeaconCategory = BeaconCategory.SCRIPTED,
    ): CategoryBeacon = CategoryBeacon(
        localId = id,
        category = category,
        position = Vec3(id.toFloat(), 10f, 20f),
        distanceSq = id.toFloat() * id.toFloat(),
    )

    @Test
    fun defaultCapacityHoldsFullParticlesPlusAllBeaconsWithin16BitIndexLimit() {
        val packer = GlesParticleBatchPacker()

        assertEquals(1536, packer.maxParticles)
        assertEquals(1 + BeaconClassifier.DEFAULT_MAX_BEACONS, packer.maxBeacons)
        assertEquals(65, packer.maxBeacons)
        assertEquals(1601, packer.maxQuads)
        assertEquals(1601 * 4 * 44, packer.vertexBufferCapacityBytes)
        assertEquals(281_776, packer.vertexBufferCapacityBytes)
        assertEquals(1601 * 6 * 2, packer.indexBufferCapacityBytes)
        assertTrue(packer.maxQuads * GlesParticleBatchPacker.VERTICES_PER_QUAD <= 65_535)
    }

    @Test
    fun multiBatchSceneAndBeaconsPackIntoSingleOrphanedUploadWithNonOverlappingOffsets() {
        val packer = GlesParticleBatchPacker()
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        // 16 distinct (textureId, emissive) batches totaling 1,024 sprites + 1 world beacon + 64 category beacons.
        val batches = LinkedHashMap<Pair<UUID, Boolean>, List<ParticleSprite>>()
        val expectedKeys = mutableListOf<Pair<UUID, Boolean>>()
        for (b in 0 until 16) {
            val key = UUID(0L, b.toLong() + 1L) to (b % 2 == 1)
            expectedKeys += key
            batches[key] = List(64) { i -> sprite(x = (b * 100 + i).toFloat()) }
        }
        val worldBeacon = WorldBeacon(label = "Target", position = Vec3(50f, 60f, 70f))
        val categoryBeacons = List(BeaconClassifier.DEFAULT_MAX_BEACONS) { i ->
            categoryBeacon(id = i.toLong() + 1L, category = BeaconCategory.entries[i % BeaconCategory.entries.size])
        }

        val totalQuads =
            packer.packFrame(
                outBuffer = buffer,
                particleBatches = batches,
                beacon = worldBeacon,
                categoryBeacons = categoryBeacons,
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
            )

        assertEquals(1024 + 65, totalQuads)
        assertEquals(16, packer.particleBatchCount)
        assertEquals(1024, packer.beaconFirstQuad)
        assertEquals(65, packer.beaconQuadCount)
        assertEquals(totalQuads * GlesParticleBatchPacker.BYTES_PER_QUAD, buffer.remaining())

        val sink = RecordingDrawSink()
        packer.dispatch(buffer, sink)

        // Exactly 1 orphan and 1 upload at offset 0 (down from 17 glBufferSubData calls).
        assertEquals(1, sink.orphanCalls)
        assertEquals(packer.vertexBufferCapacityBytes, sink.lastOrphanCapacityBytes)
        assertEquals(1, sink.uploadCalls)
        assertEquals(0, sink.lastUploadOffsetBytes)
        assertEquals(totalQuads * GlesParticleBatchPacker.BYTES_PER_QUAD, sink.lastUploadSizeBytes)
        assertEquals("orphan:${packer.vertexBufferCapacityBytes}", sink.events[0])
        assertEquals("upload:0:${totalQuads * GlesParticleBatchPacker.BYTES_PER_QUAD}", sink.events[1])

        // 16 particle batches drawn back-to-front (batch 15 farthest from origin -> batch 0 closest)
        // with non-overlapping byte offsets.
        assertEquals(16, sink.particleDraws.size)
        for (i in 0 until 16) {
            val expectedFirstQuad = i * 64
            val expectedKey = expectedKeys[15 - i]
            val draw = sink.particleDraws[i]
            assertEquals(expectedKey.first, draw.textureId)
            assertEquals(expectedKey.second, draw.emissive)
            assertEquals(64 * 6, draw.indexCount)
            assertEquals(expectedFirstQuad * 6 * 2, draw.indexByteOffset)
        }

        // Single trailing beacon draw starting immediately after the last particle quad.
        assertEquals(1, sink.beaconDraws.size)
        assertEquals(65 * 6, sink.beaconDraws[0].indexCount)
        assertEquals(1024 * 6 * 2, sink.beaconDraws[0].indexByteOffset)
        assertTrue(sink.events.last().startsWith("beacons:"))
    }

    @Test
    fun zeroSpriteAndEmptyFramesEmitZeroGlCalls() {
        val packer = GlesParticleBatchPacker()
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())
        val sink = RecordingDrawSink()

        val emptyBatches = mapOf((UUID(0L, 1L) to false) to emptyList<ParticleSprite>())
        val totalQuads =
            packer.packFrame(
                outBuffer = buffer,
                particleBatches = emptyBatches,
                beacon = null,
                categoryBeacons = emptyList(),
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
            )

        assertEquals(0, totalQuads)
        assertEquals(0, buffer.remaining())
        assertEquals(0, packer.particleBatchCount)
        assertEquals(0, packer.beaconQuadCount)

        packer.dispatch(buffer, sink)
        assertEquals(0, sink.orphanCalls)
        assertEquals(0, sink.uploadCalls)
        assertTrue(sink.particleDraws.isEmpty())
        assertTrue(sink.beaconDraws.isEmpty())
    }

    @Test
    fun fullBudgetAndExcessBeaconsClampSafelyWithoutBufferOverflow() {
        val packer = GlesParticleBatchPacker()
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        // 1,600 sprites requested (clamped to 1,536), 1 world beacon, and 80 category beacons (clamped to 64).
        val batches =
            linkedMapOf(
                (UUID(0L, 10L) to false) to List(1000) { sprite(x = it.toFloat()) },
                (UUID(0L, 20L) to true) to List(600) { sprite(x = (1000 + it).toFloat()) },
            )
        val worldBeacon = WorldBeacon(label = "Goal", position = Vec3(1f, 2f, 3f))
        val excessCategoryBeacons = List(80) { i -> categoryBeacon(id = i.toLong() + 1L) }

        val totalQuads =
            packer.packFrame(
                outBuffer = buffer,
                particleBatches = batches,
                beacon = worldBeacon,
                categoryBeacons = excessCategoryBeacons,
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
            )

        assertEquals(1601, totalQuads)
        assertEquals(2, packer.particleBatchCount)
        // Batch 1 (x = 1000..1535, 536 sprites) is farther from origin than Batch 0 (x = 0..999, 1000 sprites).
        assertEquals(0, packer.batchFirstQuad(0))
        assertEquals(536, packer.batchQuadCount(0))
        assertEquals(536, packer.batchFirstQuad(1))
        assertEquals(1000, packer.batchQuadCount(1))
        assertEquals(1536, packer.beaconFirstQuad)
        assertEquals(65, packer.beaconQuadCount)
        assertEquals(packer.vertexBufferCapacityBytes, buffer.remaining())
    }

    @Test
    fun vertexPayloadPreservesSpriteAndBeaconGeometryAndColors() {
        val packer = GlesParticleBatchPacker(maxParticles = 4, maxBeacons = 4)
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        val s =
            sprite(
                x = 10f,
                y = 20f,
                z = 30f,
                sizeX = 2f,
                sizeY = 4f,
                r = 0.2f,
                g = 0.4f,
                b = 0.6f,
                a = 0.8f,
                glow = 0.75f,
                emissive = true,
            )
        val cb = CategoryBeacon(localId = 7L, category = BeaconCategory.PHYSICAL, position = Vec3(5f, 6f, 7f), distanceSq = 1f)

        val totalQuads =
            packer.packFrame(
                outBuffer = buffer,
                particleBatches = mapOf((UUID(0L, 1L) to false) to listOf(s)),
                beacon = null,
                categoryBeacons = listOf(cb),
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
                beaconHalfWidth = 0.01f, // clamped to 0.08f
            )

        assertEquals(2, totalQuads)

        // Sprite quad: bottom-left corner at (10 - 1, 20, 30 - 2) = (9, 20, 28), uv = (0, 0), params = (0.75, 1.0).
        assertEquals(9f, buffer.getFloat(), 1e-5f)
        assertEquals(20f, buffer.getFloat(), 1e-5f)
        assertEquals(28f, buffer.getFloat(), 1e-5f)
        assertEquals(0.2f, buffer.getFloat(), 1e-5f)
        assertEquals(0.4f, buffer.getFloat(), 1e-5f)
        assertEquals(0.6f, buffer.getFloat(), 1e-5f)
        assertEquals(0.8f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(0.75f, buffer.getFloat(), 1e-5f)
        assertEquals(1f, buffer.getFloat(), 1e-5f)

        // Jump to second quad (category beacon), vertex 2 (top-right): (5 + 0.08, 6, 7 + 96), uv = (1, 1), params = (0, 1).
        val beaconV2Offset = GlesParticleBatchPacker.BYTES_PER_QUAD + 2 * GlesParticleBatchPacker.VERTEX_STRIDE_BYTES
        buffer.position(beaconV2Offset)
        assertEquals(5.08f, buffer.getFloat(), 1e-5f)
        assertEquals(6f, buffer.getFloat(), 1e-5f)
        assertEquals(7f + CATEGORY_BEACON_HEIGHT_METERS, buffer.getFloat(), 1e-5f)
        assertEquals(BeaconCategory.PHYSICAL.r, buffer.getFloat(), 1e-5f)
        assertEquals(BeaconCategory.PHYSICAL.g, buffer.getFloat(), 1e-5f)
        assertEquals(BeaconCategory.PHYSICAL.b, buffer.getFloat(), 1e-5f)
        assertEquals(BeaconCategory.PHYSICAL.a, buffer.getFloat(), 1e-5f)
        assertEquals(1f, buffer.getFloat(), 1e-5f)
        assertEquals(1f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(1f, buffer.getFloat(), 1e-5f)
    }

    @Test
    fun scratchStorageReusesCleanlyAcrossGrowingAndShrinkingFrames() {
        val packer = GlesParticleBatchPacker()
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        // Frame 1: 40 distinct batches (exceeds initial scratch capacity of 32).
        val manyBatches = LinkedHashMap<Pair<UUID, Boolean>, List<ParticleSprite>>()
        for (i in 0 until 40) {
            manyBatches[UUID(0L, i.toLong() + 1L) to (i % 2 == 0)] = listOf(sprite(x = i.toFloat()))
        }
        val frame1Quads =
            packer.packFrame(
                outBuffer = buffer,
                particleBatches = manyBatches,
                beacon = null,
                categoryBeacons = emptyList(),
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
            )
        assertEquals(40, frame1Quads)
        assertEquals(40, packer.particleBatchCount)

        // Frame 2: only 1 beacon, 0 particles.
        val frame2Quads =
            packer.packFrame(
                outBuffer = buffer,
                particleBatches = emptyMap(),
                beacon = WorldBeacon(label = "Home", position = Vec3(0f, 0f, 0f)),
                categoryBeacons = emptyList(),
                rx = 1f,
                ry = 0f,
                rz = 0f,
                ux = 0f,
                uy = 0f,
                uz = 1f,
            )
        assertEquals(1, frame2Quads)
        assertEquals(0, packer.particleBatchCount)
        assertEquals(0, packer.beaconFirstQuad)
        assertEquals(1, packer.beaconQuadCount)

        val sink = RecordingDrawSink()
        packer.dispatch(buffer, sink)
        assertEquals(1, sink.orphanCalls)
        assertEquals(1, sink.uploadCalls)
        assertTrue(sink.particleDraws.isEmpty())
        assertEquals(1, sink.beaconDraws.size)
        assertEquals(0, sink.beaconDraws[0].indexByteOffset)
        assertEquals(6, sink.beaconDraws[0].indexCount)
    }

    @Test
    fun fillQuadIndicesGeneratesSequential16BitTriangleIndices() {
        val packer = GlesParticleBatchPacker()
        val idxBuf = ByteBuffer.allocateDirect(packer.indexBufferCapacityBytes).order(ByteOrder.nativeOrder())
        packer.fillQuadIndices(idxBuf)

        assertEquals(packer.indexBufferCapacityBytes, idxBuf.remaining())
        // Verify first quad (0,1,2, 0,2,3)
        assertEquals(0, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(1, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(2, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(0, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(2, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(3, idxBuf.getShort().toInt() and 0xFFFF)

        // Verify last quad (1600 -> base vertex 6400)
        val lastQuadByteOffset = (packer.maxQuads - 1) * 6 * 2
        idxBuf.position(lastQuadByteOffset)
        assertEquals(6400, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(6401, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(6402, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(6400, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(6402, idxBuf.getShort().toInt() and 0xFFFF)
        assertEquals(6403, idxBuf.getShort().toInt() and 0xFFFF)
    }

    @Test
    fun sortsInterleavedSpritesBackToFrontAndCoalescesConsecutiveMatchingRuns() {
        val packer = GlesParticleBatchPacker(maxParticles = 16, maxBeacons = 4)
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        val texA = UUID(0L, 100L)
        val texB = UUID(0L, 200L)
        // Camera sits at (10, 0, 0). Distances along X:
        //  farA1 (x=50, d=40), farA2 (x=40, d=30) -> coalesced texA run (2 quads)
        //  midB  (x=30, d=20)                     -> texB run (1 quad)
        //  nearA (x=15, d=5)                      -> texA run (1 quad)
        val batches = linkedMapOf(
            (texA to false) to listOf(
                sprite(x = 15f, y = 0f, z = 0f, sizeX = 0f, sizeY = 0f, r = 0.1f),
                sprite(x = 50f, y = 0f, z = 0f, sizeX = 0f, sizeY = 0f, r = 0.9f),
                sprite(x = 40f, y = 0f, z = 0f, sizeX = 0f, sizeY = 0f, r = 0.7f),
            ),
            (texB to true) to listOf(
                sprite(x = 30f, y = 0f, z = 0f, sizeX = 0f, sizeY = 0f, r = 0.5f, emissive = true),
            ),
        )

        val totalQuads = packer.packFrame(
            outBuffer = buffer,
            particleBatches = batches,
            beacon = null,
            categoryBeacons = emptyList(),
            rx = 1f,
            ry = 0f,
            rz = 0f,
            ux = 0f,
            uy = 0f,
            uz = 1f,
            camX = 10f,
            camY = 0f,
            camZ = 0f,
        )

        assertEquals(4, totalQuads)
        assertEquals(3, packer.particleBatchCount)

        // Run 0: texA (non-emissive), 2 quads coalesced (x=50, x=40)
        assertEquals(texA, packer.batchTextureId(0))
        assertEquals(false, packer.batchEmissive(0))
        assertEquals(0, packer.batchFirstQuad(0))
        assertEquals(2, packer.batchQuadCount(0))

        // Run 1: texB (emissive), 1 quad (x=30)
        assertEquals(texB, packer.batchTextureId(1))
        assertEquals(true, packer.batchEmissive(1))
        assertEquals(2, packer.batchFirstQuad(1))
        assertEquals(1, packer.batchQuadCount(1))

        // Run 2: texA (non-emissive), 1 quad (x=15)
        assertEquals(texA, packer.batchTextureId(2))
        assertEquals(false, packer.batchEmissive(2))
        assertEquals(3, packer.batchFirstQuad(2))
        assertEquals(1, packer.batchQuadCount(2))

        // Verify vertex 0 X coordinate of each quad is strictly descending in distance from camX=10.
        val expectedX = floatArrayOf(50f, 40f, 30f, 15f)
        for (q in expectedX.indices) {
            buffer.position(q * GlesParticleBatchPacker.BYTES_PER_QUAD)
            assertEquals(expectedX[q], buffer.getFloat(), 1e-5f)
        }
    }

    @Test
    fun velocityFollowingSpriteOrientsQuadAlongProjectedVelocityAndFallsBackWhenStationary() {
        val packer = GlesParticleBatchPacker(maxParticles = 8, maxBeacons = 4)
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        // Camera plane: R = (1, 0, 0), U = (0, 0, 1).
        // Moving sprite at (10, 0, 0) with velocity along +X (4, 0, 0):
        //   rotU = (1, 0, 0), rotR = (0, 0, -1).
        //   With sizeX=2 (hx=1), sizeY=6 (hy=3):
        //   v0 = center - rotR*hx - rotU*hy = (10 - 3, 0, 0 + 1) = (7, 0, 1)
        //   v2 = center + rotR*hx + rotU*hy = (10 + 3, 0, 0 - 1) = (13, 0, -1)
        val moving = sprite(
            x = 10f,
            y = 0f,
            z = 0f,
            sizeX = 2f,
            sizeY = 6f,
            followVelocity = true,
            vx = 4f,
            vy = 0f,
            vz = 0f,
        )
        // Stationary sprite closer to camera at (2, 0, 0) with followVelocity=true and zero velocity:
        //   Falls back to R=(1,0,0), U=(0,0,1).
        //   With sizeX=2 (hx=1), sizeY=4 (hy=2):
        //   v0 = (2 - 1, 0, 0 - 2) = (1, 0, -2)
        //   v2 = (2 + 1, 0, 0 + 2) = (3, 0, 2)
        val stationary = sprite(
            x = 2f,
            y = 0f,
            z = 0f,
            sizeX = 2f,
            sizeY = 4f,
            followVelocity = true,
            vx = 0f,
            vy = 0f,
            vz = 0f,
        )

        val totalQuads = packer.packFrame(
            outBuffer = buffer,
            particleBatches = mapOf((UUID(0L, 1L) to false) to listOf(stationary, moving)),
            beacon = null,
            categoryBeacons = emptyList(),
            rx = 1f,
            ry = 0f,
            rz = 0f,
            ux = 0f,
            uy = 0f,
            uz = 1f,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
        )
        assertEquals(2, totalQuads)

        // Quad 0 is moving (farther at x=10).
        buffer.position(0)
        assertEquals(7f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(1f, buffer.getFloat(), 1e-5f)

        buffer.position(2 * GlesParticleBatchPacker.VERTEX_STRIDE_BYTES)
        assertEquals(13f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(-1f, buffer.getFloat(), 1e-5f)

        // Quad 1 is stationary (closer at x=2), using camera R/U fallback.
        val q1Offset = GlesParticleBatchPacker.BYTES_PER_QUAD
        buffer.position(q1Offset)
        assertEquals(1f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(-2f, buffer.getFloat(), 1e-5f)

        buffer.position(q1Offset + 2 * GlesParticleBatchPacker.VERTEX_STRIDE_BYTES)
        assertEquals(3f, buffer.getFloat(), 1e-5f)
        assertEquals(0f, buffer.getFloat(), 1e-5f)
        assertEquals(2f, buffer.getFloat(), 1e-5f)
    }

    @Test
    fun packedGlowAndEmissiveAttributesClampNonFiniteAndOutOfRangeValues() {
        val packer = GlesParticleBatchPacker(maxParticles = 4, maxBeacons = 2)
        val buffer = ByteBuffer.allocateDirect(packer.vertexBufferCapacityBytes).order(ByteOrder.nativeOrder())

        val litLow = sprite(x = 30f, glow = -0.5f, emissive = false)
        val glowingHigh = sprite(x = 20f, glow = 2.5f, emissive = true)
        val nanGlow = sprite(x = 10f, glow = Float.NaN, emissive = false)
        val worldBeacon = WorldBeacon(label = "Beacon", position = Vec3(5f, 5f, 5f))

        val totalQuads = packer.packFrame(
            outBuffer = buffer,
            particleBatches = mapOf((UUID(0L, 1L) to false) to listOf(nanGlow, glowingHigh, litLow)),
            beacon = worldBeacon,
            categoryBeacons = emptyList(),
            rx = 1f,
            ry = 0f,
            rz = 0f,
            ux = 0f,
            uy = 0f,
            uz = 1f,
        )
        assertEquals(4, totalQuads)

        fun readParams(quadIndex: Int): Pair<Float, Float> {
            buffer.position(quadIndex * GlesParticleBatchPacker.BYTES_PER_QUAD + 36)
            return buffer.getFloat() to buffer.getFloat()
        }

        // Quad 0: litLow (x=30) -> glow clamped to 0, emissive 0
        assertEquals(0f to 0f, readParams(0))
        // Quad 1: glowingHigh (x=20) -> glow clamped to 1, emissive 1
        assertEquals(1f to 1f, readParams(1))
        // Quad 2: nanGlow (x=10) -> NaN glow sanitized to 0, emissive 0
        assertEquals(0f to 0f, readParams(2))
        // Quad 3: trailing world beacon -> fullbright (emissive=1) with glow=0
        assertEquals(0f to 1f, readParams(3))
    }
}
