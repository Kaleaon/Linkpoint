@file:Suppress("ktlint:standard:filename")

package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.ParticleSprite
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
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Encodes a 32-bit IEEE-754 float into IEEE-754 binary16 (half-precision) bits without heap
 * allocations. Non-finite inputs are clamped cleanly (`NaN` -> `0.0`, `±Inf` or overflow -> `±65504.0`).
 */
internal fun floatToHalfBits(value: Float): Short {
    if (value.isNaN()) return 0
    val bits = java.lang.Float.floatToRawIntBits(value)
    val sign = (bits ushr 16) and 0x8000
    val absBits = bits and 0x7FFF_FFFF
    if (absBits >= 0x477F_E000) {
        return (sign or 0x7BFF).toShort()
    }
    if (absBits < 0x3300_0000) {
        return sign.toShort()
    }
    val exp = (absBits ushr 23) - 127
    val mantissa = absBits and 0x007F_FFFF
    if (exp < -14) {
        val shift = (-14 - exp) + 13
        val fullMantissa = mantissa or 0x0080_0000
        val roundBit = 1 shl (shift - 1)
        var halfMant = fullMantissa ushr shift
        val remainder = fullMantissa and ((1 shl shift) - 1)
        if (remainder > roundBit || (remainder == roundBit && (halfMant and 1) != 0)) {
            halfMant++
        }
        return (sign or halfMant).toShort()
    }
    val halfExp = exp + 15
    var halfMant = mantissa ushr 13
    val remainder = mantissa and 0x1FFF
    if (remainder > 0x1000 || (remainder == 0x1000 && (halfMant and 1) != 0)) {
        halfMant++
        if (halfMant == 0x400) {
            halfMant = 0
            val nextExp = halfExp + 1
            if (nextExp >= 31) return (sign or 0x7BFF).toShort()
            return (sign or (nextExp shl 10)).toShort()
        }
    }
    return (sign or (halfExp shl 10) or halfMant).toShort()
}

/** Decodes IEEE-754 binary16 bits back to a 32-bit float (used for validation and tests). */
internal fun halfBitsToFloat(bits: Short): Float {
    val raw = bits.toInt() and 0xFFFF
    val sign = (raw and 0x8000) shl 16
    val exp = (raw ushr 10) and 0x1F
    val mant = raw and 0x03FF
    val floatBits = when (exp) {
        0 -> {
            if (mant == 0) {
                sign
            } else {
                var e = -14
                var m = mant
                while ((m and 0x0400) == 0) {
                    m = m shl 1
                    e--
                }
                m = m and 0x03FF
                sign or ((e + 127) shl 23) or (m shl 13)
            }
        }

        31 -> sign or 0x7F80_0000 or (mant shl 13)

        else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
    }
    return java.lang.Float.intBitsToFloat(floatBits)
}

/** Converts a single sRGB color channel in `[0, 1]` to linear light. */
internal fun srgbToLinearChannel(c: Float): Float {
    val clamped = if (c.isFinite()) c.coerceIn(0f, 1f) else 0f
    return if (clamped <= 0.04045f) {
        clamped / 12.92f
    } else {
        ((clamped + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
}

/**
 * Computes linear scene irradiance `(ambient + sun * 0.5)` for non-emissive particle billboards,
 * clamped to a physically plausible floor so midnight smoke remains dimly legible.
 */
internal fun computeParticleSceneIrradiance(
    ambient: FloatArray,
    lightColor: FloatArray,
    outIrradiance: FloatArray,
) {
    for (i in 0..2) {
        val a = if (i < ambient.size && ambient[i].isFinite()) ambient[i].coerceAtLeast(0f) else 0f
        val l = if (i < lightColor.size && lightColor[i].isFinite()) lightColor[i].coerceAtLeast(0f) else 0f
        outIrradiance[i] = (a + l * 0.5f).coerceIn(
            ParticleBatch.MIN_NON_EMISSIVE_IRRADIANCE,
            ParticleBatch.MAX_SCENE_IRRADIANCE,
        )
    }
}

/**
 * Computes linear HDR radiance for one particle RGB channel: converts sRGB to linear, modulates
 * non-emissive particles by scene irradiance, and applies the HDR glow bloom boost.
 */
internal fun computeParticleHdrChannel(
    srgbChannel: Float,
    emissive: Boolean,
    sceneIrradianceChannel: Float,
    glow: Float,
): Float {
    val linear = srgbToLinearChannel(srgbChannel)
    val lit = if (emissive) {
        linear
    } else {
        val safeIrradiance = if (sceneIrradianceChannel.isFinite()) {
            sceneIrradianceChannel.coerceAtLeast(ParticleBatch.MIN_NON_EMISSIVE_IRRADIANCE)
        } else {
            ParticleBatch.MIN_NON_EMISSIVE_IRRADIANCE
        }
        linear * safeIrradiance
    }
    val safeGlow = if (glow.isFinite()) glow.coerceIn(0f, 1f) else 0f
    return lit * (1f + safeGlow * ParticleBatch.PARTICLE_GLOW_BLOOM_GAIN)
}

/**
 * Resolves the orthonormal quad basis `(rotR, rotU)` in the camera plane into [outBasis]
 * (`[rotRx, rotRy, rotRz, rotUx, rotUy, rotUz]`). When [followVelocity] is true and the velocity
 * projection onto `(R, U)` exceeds epsilon, aligns `+Y` (`rotU`) with the projected velocity vector.
 */
internal fun resolveParticleBillboardBasis(
    followVelocity: Boolean,
    vx: Float,
    vy: Float,
    vz: Float,
    rx: Float,
    ry: Float,
    rz: Float,
    ux: Float,
    uy: Float,
    uz: Float,
    outBasis: FloatArray,
) {
    if (followVelocity) {
        val projR = vx * rx + vy * ry + vz * rz
        val projU = vx * ux + vy * uy + vz * uz
        val lenSq = projR * projR + projU * projU
        if (lenSq.isFinite() && lenSq > ParticleBatch.VELOCITY_ALIGN_EPSILON_SQ) {
            val invLen = 1f / sqrt(lenSq)
            val dirR = projR * invLen
            val dirU = projU * invLen
            // rotR = dirU * R - dirR * U; rotU = dirR * R + dirU * U
            outBasis[0] = dirU * rx - dirR * ux
            outBasis[1] = dirU * ry - dirR * uy
            outBasis[2] = dirU * rz - dirR * uz
            outBasis[3] = dirR * rx + dirU * ux
            outBasis[4] = dirR * ry + dirU * uy
            outBasis[5] = dirR * rz + dirU * uz
            return
        }
    }
    outBasis[0] = rx
    outBasis[1] = ry
    outBasis[2] = rz
    outBasis[3] = ux
    outBasis[4] = uy
    outBasis[5] = uz
}

/**
 * Gates soft-particle depth fade to Standard/High tiers when a scene depth texture is available
 * and neither Battery Saver nor the adaptive governor's CONSERVE budget is active.
 */
internal fun shouldEnableParticleSoftDepthFade(
    deviceTier: DeviceTier,
    batterySaverEnabled: Boolean,
    conserveBudget: Boolean,
    hasSceneDepthTexture: Boolean,
): Boolean = hasSceneDepthTexture &&
    deviceTier != DeviceTier.CONSTRAINED &&
    !batterySaverEnabled &&
    !conserveBudget

/**
 * Per-[DeviceTier] capacity limits for Filament [ParticleBatch] allocations.
 */
internal data class FilamentParticleBufferLimits(
    val batchCapacity: Int,
    val maxBatches: Int,
) {
    /** Combined GPU VB/IB + 3-slot [DirectVertexBufferRing] bytes per allocated [ParticleBatch]. */
    val estimatedBytesPerBatch: Int
        get() {
            val vertexBytes = batchCapacity * ParticleBatch.VERTICES_PER_QUAD * ParticleBatch.VERTEX_STRIDE_BYTES
            val indexBytes = batchCapacity * ParticleBatch.INDICES_PER_QUAD * ParticleBatch.INDEX_BYTES
            val ringBytes = vertexBytes * DirectVertexBufferRing.DEFAULT_SLOT_COUNT
            return vertexBytes + indexBytes + ringBytes
        }

    /** Peak combined GPU + direct native bytes if all [maxBatches] slots are resident simultaneously. */
    val estimatedPeakBytes: Int
        get() = estimatedBytesPerBatch * maxBatches
}

/**
 * Scales Filament [ParticleBatch] per-batch quad capacity and maximum concurrent batch count from
 * [DeviceTierDefaults.maxParticles], keeping every batch within the global particle ceiling on
 * [DeviceTier.CONSTRAINED] while preserving existing [DeviceTier.HIGH_END] ceilings.
 */
internal fun resolveFilamentParticleBufferLimits(deviceTier: DeviceTier): FilamentParticleBufferLimits {
    val maxParticles = DeviceTierDefaults.forTier(deviceTier).maxParticles
    val batchCapacity = maxParticles.coerceIn(1, ParticleBatch.DEFAULT_CAPACITY)
    val highEndMaxParticles = DeviceTierDefaults.HIGH_END.maxParticles.coerceAtLeast(1)
    val maxBatches =
        ((maxParticles * ParticleBatch.HIGH_END_MAX_BATCHES) / highEndMaxParticles)
            .coerceIn(ParticleBatch.MIN_BATCHES, ParticleBatch.HIGH_END_MAX_BATCHES)
    return FilamentParticleBufferLimits(
        batchCapacity = batchCapacity,
        maxBatches = maxBatches,
    )
}

/**
 * Rotates CPU vertex writes across a fixed ring of persistent native-order direct [ByteBuffer]
 * slots so Filament's asynchronous `setBufferAt` uploads never race with subsequent frames while
 * keeping steady-state updates allocation-free.
 */
internal class DirectVertexBufferRing(
    val byteCapacity: Int,
    val slotCount: Int = DEFAULT_SLOT_COUNT,
) {
    private var slots: Array<ByteBuffer>?
    private var nextIndex: Int = 0

    init {
        require(byteCapacity > 0) { "byteCapacity must be positive (was $byteCapacity)" }
        require(slotCount >= 2) { "slotCount must be at least 2 (was $slotCount)" }
        slots = Array(slotCount) {
            ByteBuffer.allocateDirect(byteCapacity).order(ByteOrder.nativeOrder())
        }
    }

    fun acquire(): ByteBuffer {
        val ring = checkNotNull(slots) { "DirectVertexBufferRing has been released" }
        val buf = ring[nextIndex]
        nextIndex = (nextIndex + 1) % ring.size
        buf.clear()
        return buf
    }

    fun release() {
        slots = null
        nextIndex = 0
    }

    companion object {
        const val DEFAULT_SLOT_COUNT: Int = 3
    }
}

/**
 * Draws up to [capacity] camera-facing particle quads in one renderable. Vertices are rebuilt on
 * the CPU each frame in world space, so the entity keeps an identity transform.
 */
class ParticleBatch(
    private val engine: Engine,
    private val scene: Scene,
    material: MaterialInstance,
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val stride = VERTEX_STRIDE_BYTES // position (12) + linear HDR HALF4 color (8) + uv (8)
    private val vb: VertexBuffer
    private val ib: IndexBuffer
    private val entity: Int
    private val dataRing: DirectVertexBufferRing
    private val quadBasis = FloatArray(6)
    private val rm get() = engine.renderableManager

    init {
        require(capacity in 1..MAX_UNSIGNED_SHORT_QUADS) {
            "ParticleBatch capacity must be in 1..$MAX_UNSIGNED_SHORT_QUADS (was $capacity)"
        }
        vb = VertexBuffer.Builder().bufferCount(1).vertexCount(capacity * VERTICES_PER_QUAD)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, stride)
            .attribute(VertexBuffer.VertexAttribute.COLOR, 0, VertexBuffer.AttributeType.HALF4, 12, stride)
            .attribute(VertexBuffer.VertexAttribute.UV0, 0, VertexBuffer.AttributeType.FLOAT2, 20, stride)
            .build(engine)
        ib = IndexBuffer.Builder().indexCount(capacity * INDICES_PER_QUAD).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        entity = EntityManager.get().create()
        dataRing = DirectVertexBufferRing(capacity * VERTICES_PER_QUAD * stride)

        val idx = ByteBuffer.allocateDirect(capacity * INDICES_PER_QUAD * INDEX_BYTES).order(ByteOrder.nativeOrder())
        for (q in 0 until capacity) {
            val b = q * VERTICES_PER_QUAD
            for (i in intArrayOf(b, b + 1, b + 2, b, b + 2, b + 3)) idx.putShort(i.toShort())
        }
        idx.flip()
        ib.setBuffer(engine, idx)
        RenderableManager.Builder(1)
            .boundingBox(Box(0f, 0f, 0f, 1.0e5f, 1.0e5f, 1.0e5f))
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, 0)
            .material(0, material)
            .priority(FilamentRenderPolicy.PRIORITY_TRANSPARENT_AND_PARTICLES)
            .culling(false)
            .castShadows(false)
            .receiveShadows(false)
            .layerMask(WaterRenderLayers.NON_CASTER_LAYER_SELECT, WaterRenderLayers.NON_CASTER_LAYER_VALUES)
            .build(engine, entity)
        scene.addEntity(entity)
    }

    /**
     * Fill the batch with camera-facing sprites, clamping runaway sizes and softly fading
     * particles that clip right into the camera lens.
     *
     * @return Number of visible particle quads written into the GPU vertex buffer.
     */
    fun update(
        sprites: List<ParticleSprite>,
        rx: Float,
        ry: Float,
        rz: Float,
        ux: Float,
        uy: Float,
        uz: Float,
        camX: Float,
        camY: Float,
        camZ: Float,
        irradianceR: Float = 1f,
        irradianceG: Float = 1f,
        irradianceB: Float = 1f,
    ): Int {
        if (sprites.isEmpty()) {
            rm.setGeometryAt(rm.getInstance(entity), 0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, 0)
            return 0
        }
        val data = dataRing.acquire()
        val basis = quadBasis
        var written = 0
        for (i in sprites.indices) {
            if (written >= capacity) break
            val s = sprites[i]
            val dx = s.x - camX
            val dy = s.y - camY
            val dz = s.z - camZ
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            val nearFade = FilamentRenderPolicy.particleNearCameraAlphaFactor(dist)
            val effectiveAlpha = (s.a.coerceIn(0f, 1f) * nearFade)
            if (effectiveAlpha <= 0.004f) continue

            val hx = FilamentRenderPolicy.sanitizeParticleScale(s.sizeX) * 0.5f
            val hy = FilamentRenderPolicy.sanitizeParticleScale(s.sizeY) * 0.5f
            val rHalf = floatToHalfBits(computeParticleHdrChannel(s.r, s.emissive, irradianceR, s.glow))
            val gHalf = floatToHalfBits(computeParticleHdrChannel(s.g, s.emissive, irradianceG, s.glow))
            val bHalf = floatToHalfBits(computeParticleHdrChannel(s.b, s.emissive, irradianceB, s.glow))
            val aHalf = floatToHalfBits(effectiveAlpha)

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
                outBasis = basis,
            )
            val rxH = basis[0] * hx
            val ryH = basis[1] * hx
            val rzH = basis[2] * hx
            val uxH = basis[3] * hy
            val uyH = basis[4] * hy
            val uzH = basis[5] * hy
            // Bottom-left (-1, -1, 0, 0)
            data.putFloat(s.x - rxH - uxH).putFloat(s.y - ryH - uyH).putFloat(s.z - rzH - uzH)
                .putShort(rHalf).putShort(gHalf).putShort(bHalf).putShort(aHalf)
                .putFloat(0f).putFloat(0f)
            // Bottom-right (+1, -1, 1, 0)
            data.putFloat(s.x + rxH - uxH).putFloat(s.y + ryH - uyH).putFloat(s.z + rzH - uzH)
                .putShort(rHalf).putShort(gHalf).putShort(bHalf).putShort(aHalf)
                .putFloat(1f).putFloat(0f)
            // Top-right (+1, +1, 1, 1)
            data.putFloat(s.x + rxH + uxH).putFloat(s.y + ryH + uyH).putFloat(s.z + rzH + uzH)
                .putShort(rHalf).putShort(gHalf).putShort(bHalf).putShort(aHalf)
                .putFloat(1f).putFloat(1f)
            // Top-left (-1, +1, 0, 1)
            data.putFloat(s.x - rxH + uxH).putFloat(s.y - ryH + uyH).putFloat(s.z - rzH + uzH)
                .putShort(rHalf).putShort(gHalf).putShort(bHalf).putShort(aHalf)
                .putFloat(0f).putFloat(1f)
            written++
        }
        data.flip()
        if (written > 0) vb.setBufferAt(engine, 0, data.duplicate().order(ByteOrder.nativeOrder()))
        rm.setGeometryAt(rm.getInstance(entity), 0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, written * 6)
        return written
    }

    fun destroy() {
        dataRing.release()
        scene.remove(entity)
        engine.destroyEntity(entity)
        EntityManager.get().destroy(entity)
        engine.destroyVertexBuffer(vb)
        engine.destroyIndexBuffer(ib)
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 512
        const val MIN_BATCHES: Int = 4
        const val HIGH_END_MAX_BATCHES: Int = 12
        const val VERTEX_STRIDE_BYTES: Int = 12 + 8 + 8
        const val VERTICES_PER_QUAD: Int = 4
        const val INDICES_PER_QUAD: Int = 6
        const val INDEX_BYTES: Int = 2
        const val MAX_UNSIGNED_SHORT_QUADS: Int = 65_535 / VERTICES_PER_QUAD
        const val PARTICLE_GLOW_BLOOM_GAIN: Float = 2.5f
        const val MIN_NON_EMISSIVE_IRRADIANCE: Float = 0.08f
        const val MAX_SCENE_IRRADIANCE: Float = 4.0f
        const val VELOCITY_ALIGN_EPSILON_SQ: Float = 1e-6f
        const val DEFAULT_SOFT_FADE_DISTANCE_METERS: Float = 0.5f
    }
}
