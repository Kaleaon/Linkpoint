package app.linkpoint.viewer.world.gles

import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.WaterPrimRender
import app.linkpoint.core.scene.WaterPrimWind
import app.linkpoint.viewer.world.NativeBufferPool
import java.util.UUID

/**
 * Dedicated OpenGL ES renderer/cache for marked water prims (`WaterPrimRender.Plan.Water`),
 * mirroring the geometry and UUID-keyed caching contract of Filament's `WaterPrimRenderer`.
 *
 * - Builds complete world-space surface footprints ([WaterPrimRender.surfaceFootprint]) and
 *   finite-box vertical side walls ([WaterPrimRender.wallGeometry]).
 * - Uploads geometry through [GlesGeometryBuilder.uploadStatic] using a pooled [NativeBufferPool]
 *   scratch slab to avoid per-sync direct [java.nio.ByteBuffer] allocations.
 * - Caches GPU buffers per object [UUID] and compares cached position arrays via [contentEquals],
 *   producing zero VBO/IBO/VAO churn while water prims remain static across 200ms sync ticks.
 * - Preserves OpenGL ES 2.0 16-bit index limits (skipping surfaces exceeding 65,535 vertices on
 *   ES 2.0) and safe context-loss cleanup without calling `glDeleteBuffers` / `glDeleteVertexArrays`.
 */
internal class GlesWaterPrimRenderer(
    private val scratchPool: NativeBufferPool? = null,
    private val uploadFace: (MeshFace, Boolean, NativeBufferPool?) -> GlesMeshBuffer? = { face, isEs3, pool ->
        GlesGeometryBuilder.uploadStatic(face, isEs3 = isEs3, scratchPool = pool)
    },
    private val destroyBuffer: (GlesMeshBuffer) -> Unit = { it.destroy() },
) {
    /** One planned water prim ready for GLES reconciliation. */
    data class Entry(
        val plan: WaterPrimRender.Plan.Water,
        val geometry: WaterPrimRender.SurfaceGeometry,
        val rotation: Quat,
        val walls: WaterPrimRender.WallGeometry,
    )

    /** Cached finite-box vertical wall GPU buffer and its world-space vertex positions. */
    internal class GlesWallWater(
        var buffer: GlesMeshBuffer,
        var positions: FloatArray,
    )

    /** Cached water prim surface + optional finite-box walls + resolved per-prim shader uniforms. */
    internal class GlesPrimWater(
        val objectId: UUID,
        var surfaceBuffer: GlesMeshBuffer,
        var surfacePositions: FloatArray,
        var wall: GlesWallWater? = null,
        var waterLevel: Float = 0f,
        val fogColor: FloatArray = FloatArray(3),
        var fogDensity: Float = 0f,
        val fresnelParams: FloatArray = FloatArray(2),
        val waveDirs: FloatArray = FloatArray(4),
        var timeScale: Float = 1f,
        var dynamicWaves: Boolean = true,
        var wallAlpha: Float = 1f,
    )

    private val prims = HashMap<UUID, GlesPrimWater>()

    /** Number of active cached water prims. */
    val activeCount: Int get() = prims.size

    /** Live cached water prim entries for [GlesEnvironmentPasses.drawWater]. */
    val activePrims: Collection<GlesPrimWater> get() = prims.values

    /**
     * Reconcile cached GPU buffers and per-prim shader parameters against [entries].
     *
     * Only creates or rebuilds a [GlesMeshBuffer] when a UUID is new or its vertex positions
     * changed, and destroys buffers only for UUIDs no longer present in [entries].
     */
    fun sync(entries: List<Entry>, isEs3: Boolean) {
        if (entries.isEmpty()) {
            if (prims.isNotEmpty()) destroy()
            return
        }
        val keep = HashSet<UUID>(entries.size * 2)
        for (entry in entries) {
            val id = entry.plan.objectId ?: continue
            val surfaceCount = entry.geometry.indexCount
            if (surfaceCount <= 0 || (!isEs3 && surfaceCount > MAX_ES2_VERTICES)) continue
            var pw = prims[id]
            if (pw == null) {
                val buf = uploadFace(surfaceToMeshFace(entry.geometry), isEs3, scratchPool) ?: continue
                pw = GlesPrimWater(
                    objectId = id,
                    surfaceBuffer = buf,
                    surfacePositions = entry.geometry.positions,
                )
                prims[id] = pw
            } else if (!entry.geometry.positions.contentEquals(pw.surfacePositions)) {
                val newBuf = uploadFace(surfaceToMeshFace(entry.geometry), isEs3, scratchPool)
                if (newBuf != null) {
                    val oldBuf = pw.surfaceBuffer
                    pw.surfaceBuffer = newBuf
                    pw.surfacePositions = entry.geometry.positions
                    destroyBuffer(oldBuf)
                }
            }
            keep += id
            updateParams(pw, entry)
            syncWall(pw, entry.walls, isEs3)
        }
        if (prims.size > keep.size) {
            val iter = prims.entries.iterator()
            while (iter.hasNext()) {
                val (id, pw) = iter.next()
                if (id !in keep) {
                    destroyPrim(pw)
                    iter.remove()
                }
            }
        }
    }

    private fun updateParams(pw: GlesPrimWater, entry: Entry) {
        val p = entry.plan.params
        val c = p.colour
        val wind = WaterPrimWind.resolve(
            largeLocal = p.largeWaveDirection,
            smallLocal = p.smallWaveDirection,
            rotation = entry.rotation,
            windSpeed = p.windSpeed,
            windRotation = p.windRotation,
            timeScale = p.timeScale,
        )
        pw.waterLevel = entry.plan.waterLevel
        pw.fogColor[0] = c.r
        pw.fogColor[1] = c.g
        pw.fogColor[2] = c.b
        pw.fogDensity = p.fogDensity
        pw.fresnelParams[0] = p.fresnelScale
        pw.fresnelParams[1] = p.fresnelOffset
        pw.waveDirs[0] = wind.largeDirection[0]
        pw.waveDirs[1] = wind.largeDirection[1]
        pw.waveDirs[2] = wind.smallDirection[0]
        pw.waveDirs[3] = wind.smallDirection[1]
        pw.timeScale = wind.timeScale
        pw.dynamicWaves = p.dynamicWaves != false
        pw.wallAlpha = p.wallAlpha
    }

    private fun syncWall(pw: GlesPrimWater, walls: WaterPrimRender.WallGeometry, isEs3: Boolean) {
        val wallCount = walls.indexCount
        if (wallCount <= 0 || (!isEs3 && wallCount > MAX_ES2_VERTICES)) {
            pw.wall?.let {
                destroyBuffer(it.buffer)
                pw.wall = null
            }
            return
        }
        val existing = pw.wall
        if (existing == null) {
            val buf = uploadFace(wallsToMeshFace(walls), isEs3, scratchPool) ?: return
            pw.wall = GlesWallWater(buf, walls.positions)
        } else if (!walls.positions.contentEquals(existing.positions)) {
            val newBuf = uploadFace(wallsToMeshFace(walls), isEs3, scratchPool)
            if (newBuf != null) {
                val oldBuf = existing.buffer
                existing.buffer = newBuf
                existing.positions = walls.positions
                destroyBuffer(oldBuf)
            }
        }
    }

    /**
     * Collect translucent [GlesDrawItem] entries for visible cached finite-box side walls so the
     * caller can render them through `GlesShaderProgramId.PRIM_LIT` in a translucent pass.
     *
     * When [frustumCuller] is non-null, off-screen walls are skipped per frame using their cached
     * world-space [GlesMeshBuffer.boundsCenter] and [GlesMeshBuffer.boundsHalfExtents] with zero
     * heap allocations.
     */
    fun collectWallDrawItems(
        whiteTextureId: Int,
        cameraPos: FloatArray,
        out: MutableList<GlesDrawItem<GlesMeshBuffer>>,
        frustumCuller: FrustumCuller? = null,
    ) {
        out.clear()
        if (prims.isEmpty()) return
        val cx = cameraPos[0]
        val cy = cameraPos[1]
        val cz = cameraPos[2]
        for (pw in prims.values) {
            val wall = pw.wall ?: continue
            val center = wall.buffer.boundsCenter
            if (frustumCuller != null) {
                val half = wall.buffer.boundsHalfExtents
                if (!frustumCuller.intersectsAabb(
                        center.x - half.x,
                        center.y - half.y,
                        center.z - half.z,
                        center.x + half.x,
                        center.y + half.y,
                        center.z + half.z,
                    )
                ) {
                    continue
                }
            }
            val dx = center.x - cx
            val dy = center.y - cy
            val dz = center.z - cz
            out += GlesDrawItem(
                localId = 0L,
                mesh = wall.buffer,
                modelMatrix = IDENTITY_MATRIX,
                textureGlId = whiteTextureId,
                colorR = pw.fogColor[0],
                colorG = pw.fogColor[1],
                colorB = pw.fogColor[2],
                colorA = pw.wallAlpha,
                isTransparent = true,
                doubleSided = true,
                distSq = dx * dx + dy * dy + dz * dz,
            )
        }
        if (out.size > 1) {
            out.sortByDescending { it.distSq }
        }
    }

    /** Record all live surface and wall GPU mesh buffers so cache sweeps never reclaim them. */
    fun collectActiveMeshBuffers(out: MutableSet<GlesMeshBuffer>) {
        for (pw in prims.values) {
            out += pw.surfaceBuffer
            pw.wall?.let { out += it.buffer }
        }
    }

    /**
     * Drop all cached handles after `EGL_CONTEXT_LOST` without issuing `glDeleteBuffers` or
     * `glDeleteVertexArrays` against an invalidated GL context.
     */
    fun resetAfterContextLoss() {
        prims.clear()
    }

    /** Destroy all live surface and wall GPU buffers on an active GL context. */
    fun destroy() {
        for (pw in prims.values) {
            destroyPrim(pw)
        }
        prims.clear()
    }

    private fun destroyPrim(pw: GlesPrimWater) {
        pw.wall?.let {
            destroyBuffer(it.buffer)
            pw.wall = null
        }
        destroyBuffer(pw.surfaceBuffer)
    }

    companion object {
        const val MAX_ES2_VERTICES: Int = 65535

        /** Vertical half-extent (meters) around `waterLevel` matching `WaterPrimRenderer.footprintBounds`. */
        internal const val SURFACE_BOUNDS_HALF_Z_METERS: Float = 1f

        private val IDENTITY_MATRIX = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )

        /**
         * Allocation-free per-frame frustum visibility test for a water prim surface using its
         * cached XY [GlesMeshBuffer.boundsCenter]/[GlesMeshBuffer.boundsHalfExtents] lifted to
         * `prim.waterLevel ± SURFACE_BOUNDS_HALF_Z_METERS`.
         */
        internal fun isSurfaceVisible(prim: GlesPrimWater, frustumCuller: FrustumCuller): Boolean {
            val center = prim.surfaceBuffer.boundsCenter
            val half = prim.surfaceBuffer.boundsHalfExtents
            val halfZ = maxOf(half.z, SURFACE_BOUNDS_HALF_Z_METERS)
            return frustumCuller.intersectsAabb(
                center.x - half.x,
                center.y - half.y,
                prim.waterLevel - halfZ,
                center.x + half.x,
                center.y + half.y,
                prim.waterLevel + halfZ,
            )
        }

        /** Pack a de-indexed world-space [WaterPrimRender.SurfaceGeometry] footprint into a [MeshFace]. */
        internal fun surfaceToMeshFace(geometry: WaterPrimRender.SurfaceGeometry): MeshFace = MeshFace(
            faceIndex = 0,
            positions = geometry.positions,
            normals = FloatArray(0),
            uvs = FloatArray(0),
            indices = IntArray(geometry.indexCount) { it },
        )

        /** Pack a de-indexed world-space [WaterPrimRender.WallGeometry] into a [MeshFace]. */
        internal fun wallsToMeshFace(walls: WaterPrimRender.WallGeometry): MeshFace = MeshFace(
            faceIndex = 0,
            positions = walls.positions,
            normals = walls.normals,
            uvs = walls.uvs,
            indices = IntArray(walls.indexCount) { it },
        )
    }
}
