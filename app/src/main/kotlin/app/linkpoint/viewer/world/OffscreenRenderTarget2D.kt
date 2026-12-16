package app.linkpoint.viewer.world

import com.google.android.filament.Engine
import com.google.android.filament.RenderTarget
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport

/**
 * Probe whether the active Filament backend supports `R11F_G11F_B10F` as a color-renderable,
 * linearly filterable offscreen attachment, falling back to `RGBA8` otherwise.
 */
internal fun selectOffscreenHdrColorFormat(engine: Engine): Texture.InternalFormat {
    // OpenGL ES 3.0 mandates R11F_G11F_B10F as sampleable, so
    // Texture.isTextureFormatSupported() alone returns true even on GPUs
    // without EXT_color_buffer_float where attaching it as COLOR_ATTACHMENT
    // fails or produces black output. Filament 1.81.1's
    // Texture.isTextureFormatMipmappable() verifies both color-attachment
    // renderability and linear filterability on OpenGL ES and Vulkan.
    val colorRenderableHdr = runCatching {
        Texture.isTextureFormatSupported(engine, Texture.InternalFormat.R11F_G11F_B10F) &&
            Texture.isTextureFormatMipmappable(engine, Texture.InternalFormat.R11F_G11F_B10F)
    }.getOrDefault(false)
    return if (colorRenderableHdr) {
        Texture.InternalFormat.R11F_G11F_B10F
    } else {
        Texture.InternalFormat.RGBA8
    }
}

/**
 * Shared 2D offscreen Filament [RenderTarget] lifecycle helper for passes that render a 3D scene
 * into a sampleable `SAMPLER_2D` color attachment (`R11F_G11F_B10F` with `RGBA8` fallback) paired
 * with a `DEPTH24` depth attachment.
 *
 * Callers own the [View] and MUST unbind [texture] from all live material instances before calling
 * [setRequestedSize] or [destroyTarget].
 */
internal class OffscreenRenderTarget2D(
    private val engine: Engine,
    private val view: View,
    private val textureDestroyer: FilamentTextureDestroyer? = null,
) {
    private var colorTexture: Texture? = null
    private var depthTexture: Texture? = null
    private var renderTarget: RenderTarget? = null
    private var requestedWidth = 0
    private var requestedHeight = 0
    private var targetWidth = 0
    private var targetHeight = 0
    private var resolvedColorFormat: Texture.InternalFormat? = null

    /** Sampleable offscreen color texture, or `null` when no target is currently allocated. */
    val texture: Texture? get() = colorTexture

    /** True once an offscreen target is currently allocated. */
    val isReady: Boolean get() = renderTarget != null

    /** True once [setRequestedSize] has recorded a valid positive dimension. */
    val hasViewportSize: Boolean get() = requestedWidth > 0 && requestedHeight > 0

    private fun selectColorFormat(): Texture.InternalFormat {
        resolvedColorFormat?.let { return it }
        val format = selectOffscreenHdrColorFormat(engine)
        resolvedColorFormat = format
        return format
    }

    /**
     * Record the requested offscreen target dimensions without eagerly allocating GPU textures.
     * Immediately destroys any active target when the requested dimensions are non-positive or
     * differ from the currently allocated dimensions.
     */
    fun setRequestedSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            requestedWidth = 0
            requestedHeight = 0
            destroyTarget()
            return
        }
        requestedWidth = width
        requestedHeight = height
        if (renderTarget != null && (width != targetWidth || height != targetHeight)) {
            destroyTarget()
        }
    }

    /**
     * Lazily allocate the offscreen color, depth, and render-target handles for the recorded
     * dimensions. Falls back once to [Texture.InternalFormat.RGBA8] if allocating an HDR
     * `R11F_G11F_B10F` target fails.
     */
    fun ensureTarget(): Boolean {
        val w = requestedWidth
        val h = requestedHeight
        if (w <= 0 || h <= 0) return false
        if (renderTarget != null && w == targetWidth && h == targetHeight) return true
        destroyTarget()
        val initialFormat = selectColorFormat()
        val created = if (tryCreateTarget(w, h, initialFormat)) {
            true
        } else if (initialFormat != Texture.InternalFormat.RGBA8) {
            resolvedColorFormat = Texture.InternalFormat.RGBA8
            tryCreateTarget(w, h, Texture.InternalFormat.RGBA8)
        } else {
            false
        }
        if (created) {
            targetWidth = w
            targetHeight = h
        } else {
            targetWidth = 0
            targetHeight = 0
        }
        return created
    }

    private fun tryCreateTarget(w: Int, h: Int, colorFormat: Texture.InternalFormat): Boolean {
        var color: Texture? = null
        var depth: Texture? = null
        var target: RenderTarget? = null
        return try {
            val builtColor = Texture.Builder()
                .width(w)
                .height(h)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(colorFormat)
                .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE)
                .build(engine)
            color = builtColor
            val builtDepth = Texture.Builder()
                .width(w)
                .height(h)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.DEPTH24)
                .usage(Texture.Usage.DEPTH_ATTACHMENT)
                .build(engine)
            depth = builtDepth
            val builtTarget = RenderTarget.Builder()
                .texture(RenderTarget.AttachmentPoint.COLOR0, builtColor)
                .texture(RenderTarget.AttachmentPoint.DEPTH, builtDepth)
                .build(engine)
            target = builtTarget
            view.renderTarget = builtTarget
            view.viewport = Viewport(0, 0, w, h)
            colorTexture = builtColor
            depthTexture = builtDepth
            renderTarget = builtTarget
            true
        } catch (_: Exception) {
            target?.let {
                view.renderTarget = null
                engine.destroyRenderTarget(it)
            }
            color?.let { engine.destroyTexture(it) }
            depth?.let { engine.destroyTexture(it) }
            false
        }
    }

    /**
     * Detach [View.renderTarget], destroy the [RenderTarget], enqueue or destroy the color and
     * depth textures, and reset active dimensions to zero while preserving recorded requested
     * dimensions for lazy reallocation.
     */
    fun destroyTarget() {
        view.renderTarget = null
        renderTarget?.let { engine.destroyRenderTarget(it) }
        renderTarget = null
        colorTexture?.let {
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(it)
            } else {
                engine.destroyTexture(it)
            }
        }
        colorTexture = null
        depthTexture?.let {
            if (textureDestroyer != null) {
                textureDestroyer.enqueue(it)
            } else {
                engine.destroyTexture(it)
            }
        }
        depthTexture = null
        targetWidth = 0
        targetHeight = 0
    }
}
