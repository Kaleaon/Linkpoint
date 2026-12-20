package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.env.WeatherFrame
import app.linkpoint.core.scene.WaterRenderLayers
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Single-draw-call Filament GPU precipitation volume renderer driven by [WeatherFrame].
 *
 * Lazily allocates a deterministic 3D seed cloud sized to [DeviceTierDefaults.maxWeatherDrops]
 * for the active [DeviceTier] so rain streaks, snowfall, and sleet render with zero per-frame
 * allocations and full hardware depth occlusion behind terrain, roofs, buildings, and avatars.
 */
internal class WeatherRenderer(
    private val engine: Engine,
    private val scene: Scene,
    private val materials: Materials,
    deviceTier: DeviceTier = DeviceTier.STANDARD,
) {
    private var capacityDropCount: Int = resolveCapacityForTier(deviceTier)
    private var entity: Int = 0
    private var vb: VertexBuffer? = null
    private var ib: IndexBuffer? = null
    private var matInstance: MaterialInstance? = null
    private var inScene: Boolean = false
    private var appliedDropCount: Int = 0

    /** Configured drop-quad ceiling for the active [DeviceTier]. */
    internal val dropCapacity: Int
        get() = capacityDropCount

    /** True once GPU buffers and entity have been lazily allocated for active precipitation. */
    internal val isGpuInitialized: Boolean
        get() = entity != 0 && vb != null && ib != null && matInstance != null

    /**
     * Updates the precipitation buffer capacity for [tier] and destroys any resident GPU buffers
     * so the next active precipitation frame lazily rebuilds at the new tier's ceiling.
     */
    fun updateDeviceTier(tier: DeviceTier) {
        val nextCapacity = resolveCapacityForTier(tier)
        if (nextCapacity != capacityDropCount || isGpuInitialized) {
            destroy()
            capacityDropCount = nextCapacity
        }
    }

    private fun ensureInitialized(): Boolean {
        if (isGpuInitialized) return true
        val dropCount = capacityDropCount
        if (dropCount <= 0) return false
        val mat = materials.weatherPrecip ?: return false
        val inst = mat.createInstance()
        val vertexCount = dropCount * 4
        val indexCount = dropCount * 6

        val posBuf = ByteBuffer.allocateDirect(vertexCount * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val uv0Buf = ByteBuffer.allocateDirect(vertexCount * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val uv1Buf = ByteBuffer.allocateDirect(vertexCount * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val idxBuf = ByteBuffer.allocateDirect(indexCount * 2).order(ByteOrder.nativeOrder()).asShortBuffer()

        var state = 0x9E3779B9L
        fun nextRand(): Float {
            state = (state * 6364136223846793005L + 1442695040888963407L)
            return ((state ushr 40) and 0xFFFFFFL).toFloat() / 16777216f
        }

        val cornerU = floatArrayOf(-0.5f, 0.5f, 0.5f, -0.5f)
        val cornerV = floatArrayOf(-0.5f, -0.5f, 0.5f, 0.5f)

        for (i in 0 until dropCount) {
            val sx = nextRand() - 0.5f
            val sy = nextRand() - 0.5f
            val sz = nextRand() - 0.5f
            val phase = i.toFloat() / dropCount.toFloat()
            val variance = nextRand()

            val base = (i * 4).toShort()
            for (c in 0 until 4) {
                posBuf.put(sx)
                posBuf.put(sy)
                posBuf.put(sz)
                uv0Buf.put(cornerU[c])
                uv0Buf.put(cornerV[c])
                uv1Buf.put(phase)
                uv1Buf.put(variance)
            }
            idxBuf.put(base)
            idxBuf.put((base + 1).toShort())
            idxBuf.put((base + 2).toShort())
            idxBuf.put(base)
            idxBuf.put((base + 2).toShort())
            idxBuf.put((base + 3).toShort())
        }
        posBuf.flip()
        uv0Buf.flip()
        uv1Buf.flip()
        idxBuf.flip()

        val vertexBuffer = VertexBuffer.Builder()
            .vertexCount(vertexCount)
            .bufferCount(3)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
            .attribute(VertexBuffer.VertexAttribute.UV0, 1, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .attribute(VertexBuffer.VertexAttribute.UV1, 2, VertexBuffer.AttributeType.FLOAT2, 0, 8)
            .build(engine)
        vertexBuffer.setBufferAt(engine, 0, posBuf)
        vertexBuffer.setBufferAt(engine, 1, uv0Buf)
        vertexBuffer.setBufferAt(engine, 2, uv1Buf)

        val indexBuffer = IndexBuffer.Builder()
            .indexCount(indexCount)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        indexBuffer.setBuffer(engine, idxBuf)

        val ent = EntityManager.get().create()
        RenderableManager.Builder(1)
            .boundingBox(Box(0f, 0f, 0f, 1000f, 1000f, 1000f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vertexBuffer, indexBuffer, 0, indexCount)
            .material(0, inst)
            .culling(false)
            .castShadows(false)
            .receiveShadows(false)
            .priority(6)
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, ent)

        vb = vertexBuffer
        ib = indexBuffer
        matInstance = inst
        entity = ent
        appliedDropCount = dropCount
        return true
    }

    fun update(
        frame: WeatherFrame,
        cameraPos: FloatArray,
        timeSeconds: Float,
        enabledByFilter: Boolean,
        maxDropCount: Int = capacityDropCount,
    ) {
        val effectiveDropCount = resolveActiveDropCount(maxDropCount, capacityDropCount)
        val shouldDraw = enabledByFilter && effectiveDropCount > 0 && frame.isPrecipitationVisible && frame.activeDensity > 0.01f
        if (!shouldDraw) {
            if (inScene && entity != 0) {
                scene.remove(entity)
                inScene = false
            }
            return
        }

        if (!ensureInitialized()) return
        val inst = matInstance ?: return
        val ent = entity
        val vertexBuffer = vb ?: return
        val indexBuffer = ib ?: return
        if (ent == 0) return

        if (appliedDropCount != effectiveDropCount) {
            val rm = engine.renderableManager
            val ri = rm.getInstance(ent)
            if (ri != 0) {
                rm.setGeometryAt(
                    ri,
                    0,
                    RenderableManager.PrimitiveType.TRIANGLES,
                    vertexBuffer,
                    indexBuffer,
                    0,
                    effectiveDropCount * 6,
                )
                appliedDropCount = effectiveDropCount
            }
        }

        if (!inScene) {
            scene.addEntity(ent)
            inScene = true
        }

        inst.setParameter("uCameraPos", cameraPos[0], cameraPos[1], cameraPos[2])
        inst.setParameter("uVolumeSize", frame.volumeSizeX, frame.volumeSizeY, frame.volumeSizeZ)
        inst.setParameter("uTime", timeSeconds)
        inst.setParameter("uDensity", frame.activeDensity)
        inst.setParameter("uKind", frame.precipitationKind.shaderId)
        inst.setParameter("uFallSpeed", frame.fallSpeedMetersPerSec)
        inst.setParameter("uWindDrift", frame.windDriftX, frame.windDriftY)
        inst.setParameter("uDropSize", frame.dropWidthMeters, frame.streakHeightMeters)
        inst.setParameter("uSwayAmp", frame.swayAmplitudeMeters)
        inst.setParameter("uTint", frame.tintR, frame.tintG, frame.tintB)
        inst.setParameter("uLightningBoost", frame.lightningFlashIntensity)
    }

    fun destroy() {
        if (inScene && entity != 0) {
            scene.remove(entity)
            inScene = false
        }
        if (entity != 0) {
            engine.destroyEntity(entity)
            EntityManager.get().destroy(entity)
            entity = 0
        }
        matInstance?.let { engine.destroyMaterialInstance(it) }
        matInstance = null
        vb?.let { engine.destroyVertexBuffer(it) }
        vb = null
        ib?.let { engine.destroyIndexBuffer(it) }
        ib = null
        appliedDropCount = 0
    }

    companion object {
        const val DROP_COUNT = 1024
        private const val VERTEX_BYTES_PER_DROP = 4 * (12 + 8 + 8)
        private const val INDEX_BYTES_PER_DROP = 6 * 2
        const val BYTES_PER_DROP = VERTEX_BYTES_PER_DROP + INDEX_BYTES_PER_DROP

        fun resolveCapacityForTier(tier: DeviceTier): Int = DeviceTierDefaults.forTier(tier).maxWeatherDrops.coerceIn(0, DROP_COUNT)

        fun estimatedGpuBytes(dropCount: Int): Int = dropCount.coerceAtLeast(0) * BYTES_PER_DROP

        fun resolveActiveDropCount(
            maxDropCount: Int,
            capacity: Int = DROP_COUNT,
        ): Int = maxDropCount.coerceIn(0, capacity.coerceAtLeast(0))
    }
}
