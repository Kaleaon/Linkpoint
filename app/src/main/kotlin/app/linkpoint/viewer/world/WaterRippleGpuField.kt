package app.linkpoint.viewer.world

import app.linkpoint.core.env.AvatarWaterInteractionTracker
import app.linkpoint.core.env.WaterRippleSimulation
import app.linkpoint.core.env.WaterRippleTierConfig
import app.linkpoint.core.env.WaterSplashEvent
import com.google.android.filament.Engine
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Filament GPU bridge for [WaterRippleSimulation] and [AvatarWaterInteractionTracker].
 *
 * Lazily allocates a single bounded `RGBA8` slope texture (`32x32` = 4 KiB on Standard,
 * `64x64` = 16 KiB on High-End) only when [WaterRippleTierConfig.enabled] is `true`, and
 * releases it immediately when downgraded to a disabled tier (Constrained / Low / Battery Saver /
 * Thermal throttling / Conserve).
 *
 * Uses double-buffered direct [ByteBuffer]s so asynchronous Filament texture uploads never race
 * with CPU packing, and skips both simulation stepping and GPU uploads whenever the ripple field
 * decays to sleep.
 */
internal class WaterRippleGpuField(
    private val engine: Engine,
) {
    private val tracker = AvatarWaterInteractionTracker()
    private var simulation: WaterRippleSimulation? = null
    private var texture: Texture? = null
    private var packScratch: ByteArray? = null
    private var uploadBuffers: Array<ByteBuffer>? = null
    private var uploadSlot: Int = 0
    private var allocatedGridSize: Int = 0
    private var allocatedWorldSize: Float = 0f

    /** True while a GPU ripple texture is allocated and has active wave energy. */
    val isActive: Boolean
        get() = texture != null && (simulation?.isActive == true)

    val activeTexture: Texture?
        get() = if (isActive) texture else null

    val centerX: Float
        get() = simulation?.centerX ?: 0f

    val centerY: Float
        get() = simulation?.centerY ?: 0f

    val invWorldSize: Float
        get() = simulation?.invWorldSizeMeters ?: 0f

    /**
     * Advances the interactive ripple field for one frame, returning any throttled
     * [WaterSplashEvent] emitted on avatar water entry.
     *
     * When [config] is disabled, any previously allocated GPU texture is torn down cleanly
     * via [onBeforeDestroyTexture] before destroying the Filament texture.
     */
    fun update(
        avatarX: Float,
        avatarY: Float,
        avatarZ: Float,
        waterHeight: Float,
        dtSeconds: Float,
        config: WaterRippleTierConfig,
        onBeforeDestroyTexture: (Texture) -> Unit = {},
    ): WaterSplashEvent? {
        if (!config.enabled || config.gridSize <= 0) {
            if (texture != null) {
                releaseResources(onBeforeDestroyTexture)
            }
            return null
        }

        ensureAllocated(config, onBeforeDestroyTexture)
        val sim = simulation ?: return null
        val prevCenterX = sim.centerX
        val prevCenterY = sim.centerY
        val wasActive = sim.isActive
        val splash = tracker.update(
            avatarX = avatarX,
            avatarY = avatarY,
            avatarZ = avatarZ,
            waterHeight = waterHeight,
            dtSeconds = dtSeconds,
            simulation = sim,
        )
        val anchorShifted = sim.centerX != prevCenterX || sim.centerY != prevCenterY
        val wakeActivated = !wasActive && sim.isActive
        val stepped = sim.advance(dtSeconds, config.stepIntervalSeconds)
        if ((stepped || splash != null || anchorShifted || wakeActivated) && sim.isActive) {
            uploadCurrentSlope(sim)
        }
        return splash
    }

    /** Injects an external splash/ripple impulse in world space (no-op if disabled). */
    fun injectImpulse(worldX: Float, worldY: Float, radiusMeters: Float, strength: Float) {
        val sim = simulation ?: return
        sim.injectImpulse(worldX, worldY, radiusMeters, strength)
        if (sim.isActive) {
            uploadCurrentSlope(sim)
        }
    }

    fun destroy(onBeforeDestroyTexture: (Texture) -> Unit = {}) {
        releaseResources(onBeforeDestroyTexture)
    }

    private fun ensureAllocated(
        config: WaterRippleTierConfig,
        onBeforeDestroyTexture: (Texture) -> Unit,
    ) {
        if (
            texture != null &&
            allocatedGridSize == config.gridSize &&
            allocatedWorldSize == config.worldSizeMeters
        ) {
            return
        }
        releaseResources(onBeforeDestroyTexture)
        val dim = config.gridSize
        val sim = WaterRippleSimulation(gridSize = dim, worldSizeMeters = config.worldSizeMeters)
        val byteSize = dim * dim * 4
        val scratch = ByteArray(byteSize)
        val buf0 = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())
        val buf1 = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())
        val tex = Texture.Builder()
            .width(dim)
            .height(dim)
            .levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .build(engine)

        simulation = sim
        packScratch = scratch
        uploadBuffers = arrayOf(buf0, buf1)
        uploadSlot = 0
        texture = tex
        allocatedGridSize = dim
        allocatedWorldSize = config.worldSizeMeters
        // Initialize neutral slope (0, 0) so first bind never reads uninitialized GPU memory.
        uploadCurrentSlope(sim)
    }

    private fun uploadCurrentSlope(sim: WaterRippleSimulation) {
        val tex = texture ?: return
        val scratch = packScratch ?: return
        val buffers = uploadBuffers ?: return
        sim.packSlopeRgba8(scratch)
        val buf = buffers[uploadSlot]
        uploadSlot = (uploadSlot + 1) and 1
        val _ = buf.clear()
        val _ = buf.put(scratch)
        val _ = buf.flip()
        val descriptor = pixelBufferDescriptor(
            buffer = buf,
            format = Texture.Format.RGBA,
            type = Texture.Type.UBYTE,
        )
        tex.setImage(engine, 0, descriptor)
    }

    private fun releaseResources(onBeforeDestroyTexture: (Texture) -> Unit) {
        val old = texture
        if (old != null) {
            onBeforeDestroyTexture(old)
            engine.destroyTexture(old)
        }
        texture = null
        simulation?.reset()
        simulation = null
        packScratch = null
        uploadBuffers = null
        allocatedGridSize = 0
        allocatedWorldSize = 0f
        tracker.reset()
    }
}
