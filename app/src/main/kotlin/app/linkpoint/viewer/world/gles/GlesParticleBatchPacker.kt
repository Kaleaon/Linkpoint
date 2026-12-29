package app.linkpoint.viewer.world.gles

import app.linkpoint.core.scene.BeaconClassifier
import app.linkpoint.core.scene.CategoryBeacon
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.world.resolveParticleBillboardBasis
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Draw command sink for [GlesParticleBatchPacker.dispatch].
 *
 * Implementations issue one VBO orphan (`glBufferData(..., null, GL_STREAM_DRAW)`), one contiguous
 * upload (`glBufferSubData(..., 0, ...)`), and indexed offset draws (`glDrawElements(..., offset)`)
 * for each particle batch and the trailing beacon batch.
 */
internal interface GlesParticleDrawSink {
    fun orphanVbo(capacityBytes: Int)

    fun uploadVbo(
        offsetBytes: Int,
        sizeBytes: Int,
        data: ByteBuffer,
    )

    fun drawParticleBatch(
        textureId: UUID,
        emissive: Boolean,
        indexCount: Int,
        indexByteOffset: Int,
    )

    fun drawBeacons(
        indexCount: Int,
        indexByteOffset: Int,
    )
}

/**
 * Pure-Kotlin per-frame vertex packer for GLES particles and sky beacons.
 *
 * Packs all non-empty `(textureId, emissive)` particle batches followed by the optional world
 * beacon and frustum-visible category beacons into one contiguous [ByteBuffer] pass, recording
 * non-overlapping `(firstQuad, quadCount)` ranges in reusable primitive scratch arrays so steady-
 * state frames allocate zero heap objects.
 */
internal class GlesParticleBatchPacker(
    val maxParticles: Int = DEFAULT_MAX_PARTICLES,
    val maxBeacons: Int = MAX_BEACON_QUADS,
) {
    init {
        require(maxParticles >= 0) { "maxParticles must be >= 0, got $maxParticles" }
        require(maxBeacons >= 0) { "maxBeacons must be >= 0, got $maxBeacons" }
        require((maxParticles + maxBeacons) * VERTICES_PER_QUAD <= MAX_UNSIGNED_SHORT_VERTICES) {
            "Total vertex count ${(maxParticles + maxBeacons) * VERTICES_PER_QUAD} exceeds 16-bit GL_UNSIGNED_SHORT limit"
        }
    }

    val maxQuads: Int = maxParticles + maxBeacons
    val vertexBufferCapacityBytes: Int = maxQuads * BYTES_PER_QUAD
    val indexBufferCapacityBytes: Int = maxQuads * INDICES_PER_QUAD * INDEX_BYTES

    private var batchTextureIds = arrayOfNulls<UUID>(INITIAL_BATCH_CAPACITY)
    private var batchEmissives = BooleanArray(INITIAL_BATCH_CAPACITY)
    private var batchFirstQuads = IntArray(INITIAL_BATCH_CAPACITY)
    private var batchQuadCounts = IntArray(INITIAL_BATCH_CAPACITY)

    private var sortSprites = arrayOfNulls<ParticleSprite>(0)
    private var sortTextureIds = arrayOfNulls<UUID>(0)
    private var sortEmissives = BooleanArray(0)
    private var sortDistSq = FloatArray(0)
    private var sortOrder = IntArray(0)
    private var sortScratch = IntArray(0)
    private val basisScratch = FloatArray(6)

    var particleBatchCount: Int = 0
        private set

    var beaconFirstQuad: Int = 0
        private set

    var beaconQuadCount: Int = 0
        private set

    var totalQuads: Int = 0
        private set

    fun batchTextureId(index: Int): UUID {
        require(index in 0 until particleBatchCount) { "Batch index $index out of bounds ($particleBatchCount)" }
        return batchTextureIds[index]!!
    }

    fun batchEmissive(index: Int): Boolean {
        require(index in 0 until particleBatchCount) { "Batch index $index out of bounds ($particleBatchCount)" }
        return batchEmissives[index]
    }

    fun batchFirstQuad(index: Int): Int {
        require(index in 0 until particleBatchCount) { "Batch index $index out of bounds ($particleBatchCount)" }
        return batchFirstQuads[index]
    }

    fun batchQuadCount(index: Int): Int {
        require(index in 0 until particleBatchCount) { "Batch index $index out of bounds ($particleBatchCount)" }
        return batchQuadCounts[index]
    }

    fun batchIndexCount(index: Int): Int = batchQuadCount(index) * INDICES_PER_QUAD

    fun batchIndexByteOffset(index: Int): Int = batchFirstQuad(index) * INDICES_PER_QUAD * INDEX_BYTES

    val beaconIndexCount: Int
        get() = beaconQuadCount * INDICES_PER_QUAD

    val beaconIndexByteOffset: Int
        get() = beaconFirstQuad * INDICES_PER_QUAD * INDEX_BYTES

    /**
     * Populates a static 16-bit `GL_UNSIGNED_SHORT` index buffer with sequential quad triangle
     * indices for `[0, maxQuads)` and flips [outBuffer] for upload.
     */
    fun fillQuadIndices(outBuffer: ByteBuffer) {
        outBuffer.clear()
        for (q in 0 until maxQuads) {
            val base = q * VERTICES_PER_QUAD
            outBuffer.putShort(base.toShort())
            outBuffer.putShort((base + 1).toShort())
            outBuffer.putShort((base + 2).toShort())
            outBuffer.putShort(base.toShort())
            outBuffer.putShort((base + 2).toShort())
            outBuffer.putShort((base + 3).toShort())
        }
        outBuffer.flip()
    }

    /**
     * Packs all active particle batches and beacons for one frame sequentially into [outBuffer],
     * flips [outBuffer] for a single `glBufferSubData` upload, and returns the total quad count.
     */
    fun packFrame(
        outBuffer: ByteBuffer,
        particleBatches: Map<Pair<UUID, Boolean>, List<ParticleSprite>>,
        beacon: WorldBeacon?,
        categoryBeacons: List<CategoryBeacon>,
        rx: Float,
        ry: Float,
        rz: Float,
        ux: Float,
        uy: Float,
        uz: Float,
        maxSpritesTotal: Int = maxParticles,
        beaconHalfWidth: Float = WORLD_BEACON_HALF_WIDTH,
        frustumCuller: FrustumCuller? = null,
        camX: Float = 0f,
        camY: Float = 0f,
        camZ: Float = 0f,
    ): Int {
        val prevBatchCount = particleBatchCount
        for (i in 0 until prevBatchCount) {
            batchTextureIds[i] = null
        }
        particleBatchCount = 0
        beaconFirstQuad = 0
        beaconQuadCount = 0
        totalQuads = 0

        outBuffer.clear()
        val effectiveMaxQuads = minOf(maxQuads, outBuffer.capacity() / BYTES_PER_QUAD)
        if (effectiveMaxQuads <= 0) {
            outBuffer.flip()
            return 0
        }

        var nextQuad = 0
        val spriteBudget = minOf(maxSpritesTotal.coerceIn(0, maxParticles), effectiveMaxQuads)
        if (spriteBudget > 0 && particleBatches.isNotEmpty()) {
            var spriteCount = 0
            for ((key, sprites) in particleBatches) {
                if (sprites.isEmpty()) continue
                val available = spriteBudget - spriteCount
                if (available <= 0) break
                val takeCount = minOf(sprites.size, available)
                ensureSortCapacity(spriteCount + takeCount)
                val texId = key.first
                val batchEmissive = key.second
                for (i in 0 until takeCount) {
                    val s = sprites[i]
                    val dx = s.x - camX
                    val dy = s.y - camY
                    val dz = s.z - camZ
                    val d2 = dx * dx + dy * dy + dz * dz
                    sortSprites[spriteCount] = s
                    sortTextureIds[spriteCount] = texId
                    sortEmissives[spriteCount] = s.emissive || batchEmissive
                    sortDistSq[spriteCount] = if (d2.isFinite()) d2 else Float.MAX_VALUE
                    sortOrder[spriteCount] = spriteCount
                    spriteCount++
                }
            }

            if (spriteCount > 0) {
                sortIndicesBackToFront(spriteCount)

                var runTexId = sortTextureIds[sortOrder[0]]!!
                var runEmissive = sortEmissives[sortOrder[0]]
                var runFirstQuad = nextQuad
                var runCount = 0

                for (i in 0 until spriteCount) {
                    val idx = sortOrder[i]
                    val s = sortSprites[idx]!!
                    val texId = sortTextureIds[idx]!!
                    val emissive = sortEmissives[idx]

                    if (runCount > 0 && (texId != runTexId || emissive != runEmissive)) {
                        recordParticleBatch(runTexId, runEmissive, runFirstQuad, runCount)
                        runTexId = texId
                        runEmissive = emissive
                        runFirstQuad = nextQuad
                        runCount = 0
                    }

                    resolveParticleBillboardBasis(
                        followVelocity = s.followVelocity,
                        vx = s.vx,
                        vy = s.vy,
                        vz = s.vz,
                        rx = rx,
                        ry = ry,
                        rz = rz,
                        ux = ux,
                        uy = uy,
                        uz = uz,
                        outBasis = basisScratch,
                    )
                    val brx = basisScratch[0]
                    val bry = basisScratch[1]
                    val brz = basisScratch[2]
                    val bux = basisScratch[3]
                    val buy = basisScratch[4]
                    val buz = basisScratch[5]
                    val hx = s.sizeX * 0.5f
                    val hy = s.sizeY * 0.5f
                    val glow = if (s.glow.isFinite()) s.glow.coerceIn(0f, 1f) else 0f
                    val emissiveFlag = if (emissive) 1f else 0f

                    putQuad(
                        outBuffer,
                        s.x - brx * hx - bux * hy,
                        s.y - bry * hx - buy * hy,
                        s.z - brz * hx - buz * hy,
                        s.x + brx * hx - bux * hy,
                        s.y + bry * hx - buy * hy,
                        s.z + brz * hx - buz * hy,
                        s.x + brx * hx + bux * hy,
                        s.y + bry * hx + buy * hy,
                        s.z + brz * hx + buz * hy,
                        s.x - brx * hx + bux * hy,
                        s.y - bry * hx + buy * hy,
                        s.z - brz * hx + buz * hy,
                        s.r,
                        s.g,
                        s.b,
                        s.a,
                        glow,
                        emissiveFlag,
                    )
                    nextQuad++
                    runCount++
                }
                if (runCount > 0) {
                    recordParticleBatch(runTexId, runEmissive, runFirstQuad, runCount)
                }

                for (i in 0 until spriteCount) {
                    sortSprites[i] = null
                    sortTextureIds[i] = null
                }
            }
        }

        beaconFirstQuad = nextQuad
        var emittedBeacons = 0
        if (beacon != null && nextQuad < effectiveMaxQuads) {
            val bx = beacon.position.x
            val by = beacon.position.y
            val bz = beacon.position.z
            val halfW = WORLD_BEACON_HALF_WIDTH
            val topZ = bz + WORLD_BEACON_HEIGHT_METERS
            putQuad(
                outBuffer,
                bx - rx * halfW,
                by - ry * halfW,
                bz,
                bx + rx * halfW,
                by + ry * halfW,
                bz,
                bx + rx * halfW,
                by + ry * halfW,
                topZ,
                bx - rx * halfW,
                by - ry * halfW,
                topZ,
                0.15f,
                0.92f,
                1.0f,
                0.78f,
                0f,
                1f,
            )
            emittedBeacons++
            nextQuad++
        }
        if (categoryBeacons.isNotEmpty() && nextQuad < effectiveMaxQuads) {
            val safeHalfW = beaconHalfWidth.coerceIn(0.08f, 1.0f)
            for (i in categoryBeacons.indices) {
                if (nextQuad >= effectiveMaxQuads) break
                val cb = categoryBeacons[i]
                val bx = cb.position.x
                val by = cb.position.y
                val bz = cb.position.z
                if (frustumCuller != null &&
                    !BeaconClassifier.isColumnVisible(
                        frustumCuller = frustumCuller,
                        x = bx,
                        y = by,
                        z = bz,
                        halfWidthMeters = safeHalfW,
                        heightMeters = CATEGORY_BEACON_HEIGHT_METERS,
                    )
                ) {
                    continue
                }
                val topZ = bz + CATEGORY_BEACON_HEIGHT_METERS
                val cat = cb.category
                putQuad(
                    outBuffer,
                    bx - rx * safeHalfW,
                    by - ry * safeHalfW,
                    bz,
                    bx + rx * safeHalfW,
                    by + ry * safeHalfW,
                    bz,
                    bx + rx * safeHalfW,
                    by + ry * safeHalfW,
                    topZ,
                    bx - rx * safeHalfW,
                    by - ry * safeHalfW,
                    topZ,
                    cat.r,
                    cat.g,
                    cat.b,
                    cat.a,
                    0f,
                    1f,
                )
                emittedBeacons++
                nextQuad++
            }
        }

        beaconQuadCount = emittedBeacons
        totalQuads = nextQuad
        outBuffer.flip()
        return totalQuads
    }

    /**
     * Dispatches one VBO orphan, one VBO upload at offset 0, and offset-indexed draw commands for
     * every recorded particle batch followed by the beacon batch. No-ops when [totalQuads] is 0.
     */
    fun dispatch(
        data: ByteBuffer,
        sink: GlesParticleDrawSink,
    ) {
        if (totalQuads <= 0) return
        sink.orphanVbo(vertexBufferCapacityBytes)
        sink.uploadVbo(0, data.remaining(), data)
        for (i in 0 until particleBatchCount) {
            sink.drawParticleBatch(
                textureId = batchTextureIds[i]!!,
                emissive = batchEmissives[i],
                indexCount = batchQuadCounts[i] * INDICES_PER_QUAD,
                indexByteOffset = batchFirstQuads[i] * INDICES_PER_QUAD * INDEX_BYTES,
            )
        }
        if (beaconQuadCount > 0) {
            sink.drawBeacons(
                indexCount = beaconQuadCount * INDICES_PER_QUAD,
                indexByteOffset = beaconFirstQuad * INDICES_PER_QUAD * INDEX_BYTES,
            )
        }
    }

    private fun ensureSortCapacity(required: Int) {
        if (required <= sortOrder.size) return
        var nextCapacity = if (sortOrder.isEmpty()) INITIAL_SORT_CAPACITY else sortOrder.size
        while (nextCapacity < required) {
            nextCapacity *= 2
        }
        nextCapacity = minOf(nextCapacity, maxParticles.coerceAtLeast(required))
        sortSprites = sortSprites.copyOf(nextCapacity)
        sortTextureIds = sortTextureIds.copyOf(nextCapacity)
        sortEmissives = sortEmissives.copyOf(nextCapacity)
        sortDistSq = sortDistSq.copyOf(nextCapacity)
        sortOrder = sortOrder.copyOf(nextCapacity)
        sortScratch = sortScratch.copyOf(nextCapacity)
    }

    /**
     * Stable, allocation-free bottom-up merge sort ordering [sortOrder] `[0, count)` by descending
     * [sortDistSq] (back-to-front relative to the camera).
     */
    private fun sortIndicesBackToFront(count: Int) {
        if (count <= 1) return
        var src = sortOrder
        var dst = sortScratch
        var width = 1
        while (width < count) {
            var left = 0
            while (left < count) {
                val mid = minOf(left + width, count)
                val right = minOf(left + width * 2, count)
                var i = left
                var j = mid
                var k = left
                while (i < mid && j < right) {
                    val idxI = src[i]
                    val idxJ = src[j]
                    if (sortDistSq[idxI] >= sortDistSq[idxJ]) {
                        dst[k++] = idxI
                        i++
                    } else {
                        dst[k++] = idxJ
                        j++
                    }
                }
                while (i < mid) dst[k++] = src[i++]
                while (j < right) dst[k++] = src[j++]
                left = right
            }
            val tmp = src
            src = dst
            dst = tmp
            width = width shl 1
        }
        if (src !== sortOrder) {
            src.copyInto(sortOrder, destinationOffset = 0, startIndex = 0, endIndex = count)
        }
    }

    private fun recordParticleBatch(
        textureId: UUID,
        emissive: Boolean,
        firstQuad: Int,
        quadCount: Int,
    ) {
        val idx = particleBatchCount
        if (idx >= batchTextureIds.size) {
            val nextCapacity = batchTextureIds.size * 2
            batchTextureIds = batchTextureIds.copyOf(nextCapacity)
            batchEmissives = batchEmissives.copyOf(nextCapacity)
            batchFirstQuads = batchFirstQuads.copyOf(nextCapacity)
            batchQuadCounts = batchQuadCounts.copyOf(nextCapacity)
        }
        batchTextureIds[idx] = textureId
        batchEmissives[idx] = emissive
        batchFirstQuads[idx] = firstQuad
        batchQuadCounts[idx] = quadCount
        particleBatchCount = idx + 1
    }

    private fun putQuad(
        outBuffer: ByteBuffer,
        x0: Float,
        y0: Float,
        z0: Float,
        x1: Float,
        y1: Float,
        z1: Float,
        x2: Float,
        y2: Float,
        z2: Float,
        x3: Float,
        y3: Float,
        z3: Float,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
        glow: Float,
        emissive: Float,
    ) {
        outBuffer
            .putFloat(x0)
            .putFloat(y0)
            .putFloat(z0)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(0f)
            .putFloat(0f)
            .putFloat(glow)
            .putFloat(emissive)
        outBuffer
            .putFloat(x1)
            .putFloat(y1)
            .putFloat(z1)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(1f)
            .putFloat(0f)
            .putFloat(glow)
            .putFloat(emissive)
        outBuffer
            .putFloat(x2)
            .putFloat(y2)
            .putFloat(z2)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(1f)
            .putFloat(1f)
            .putFloat(glow)
            .putFloat(emissive)
        outBuffer
            .putFloat(x3)
            .putFloat(y3)
            .putFloat(z3)
            .putFloat(r)
            .putFloat(g)
            .putFloat(b)
            .putFloat(a)
            .putFloat(0f)
            .putFloat(1f)
            .putFloat(glow)
            .putFloat(emissive)
    }

    companion object {
        const val VERTEX_STRIDE_BYTES: Int = 12 + 16 + 8 + 8 // pos3f + color4f + uv2f + params2f(glow, emissive)
        const val VERTICES_PER_QUAD: Int = 4
        const val INDICES_PER_QUAD: Int = 6
        const val INDEX_BYTES: Int = 2 // GL_UNSIGNED_SHORT
        const val BYTES_PER_QUAD: Int = VERTICES_PER_QUAD * VERTEX_STRIDE_BYTES
        const val MAX_UNSIGNED_SHORT_VERTICES: Int = 65_535
        const val DEFAULT_MAX_PARTICLES: Int = 1536
        const val MAX_BEACON_QUADS: Int = 1 + BeaconClassifier.DEFAULT_MAX_BEACONS
        const val WORLD_BEACON_HALF_WIDTH: Float = 0.22f
        const val WORLD_BEACON_HEIGHT_METERS: Float = 96f
        private const val INITIAL_BATCH_CAPACITY: Int = 32
        private const val INITIAL_SORT_CAPACITY: Int = 64
    }
}
