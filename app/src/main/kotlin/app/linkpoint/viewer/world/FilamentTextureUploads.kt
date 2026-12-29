package app.linkpoint.viewer.world

import com.google.android.filament.Engine
import com.google.android.filament.RenderTarget
import com.google.android.filament.Renderer
import com.google.android.filament.Texture
import java.nio.Buffer
import java.nio.ByteBuffer
import java.util.concurrent.Executor

/**
 * Centralized Filament texture upload helpers isolating `Texture.PixelBufferDescriptor`.
 *
 * Filament `1.81.0` (`gradle/libs.versions.toml`) marks `Texture.PixelBufferDescriptor` as
 * `@Deprecated` in `Texture.java` (`L870-L1154`), yet all three `Texture.setImage` overloads
 * still require a `Texture.PixelBufferDescriptor` parameter. Routing all world-renderer uploads
 * through these internal extensions keeps the single required `@Suppress("DEPRECATION")` in one
 * file so future Filament upgrades only need to update this file.
 */
@Suppress("DEPRECATION")
private object FilamentPixelBufferDescriptors {
    fun uncompressed(
        buffer: Buffer,
        format: Texture.Format,
        type: Texture.Type,
        callbackExecutor: Executor? = null,
        callback: Runnable? = null,
    ) = if (callbackExecutor != null && callback != null) {
        Texture.PixelBufferDescriptor(buffer, format, type, callbackExecutor, callback)
    } else {
        Texture.PixelBufferDescriptor(buffer, format, type)
    }

    fun compressed(
        buffer: ByteBuffer,
        compressedType: Texture.CompressedType,
        compressedSizeInBytes: Int,
        callbackExecutor: Executor? = null,
        callback: Runnable? = null,
    ) = if (callbackExecutor != null && callback != null) {
        Texture.PixelBufferDescriptor(buffer, compressedType, compressedSizeInBytes, callbackExecutor, callback)
    } else {
        Texture.PixelBufferDescriptor(buffer, compressedType, compressedSizeInBytes)
    }
}

internal fun pixelBufferDescriptor(
    buffer: Buffer,
    format: Texture.Format,
    type: Texture.Type,
    callbackExecutor: Executor? = null,
    callback: Runnable? = null,
) = FilamentPixelBufferDescriptors.uncompressed(buffer, format, type, callbackExecutor, callback)

/**
 * Build a Filament `PixelBufferDescriptor` for a pre-compressed block mip level
 * (ASTC 4x4, ETC2 EAC RGBA8, or ETC2 RGB8).
 */
internal fun compressedPixelBufferDescriptor(
    buffer: ByteBuffer,
    compressedType: Texture.CompressedType,
    compressedSizeInBytes: Int,
    callbackExecutor: Executor? = null,
    callback: Runnable? = null,
) = FilamentPixelBufferDescriptors.compressed(
    buffer,
    compressedType,
    compressedSizeInBytes,
    callbackExecutor,
    callback,
)

/** Upload a full 2D mip [level] from [buffer] into this Filament [Texture]. */
internal fun Texture.uploadImage(
    engine: Engine,
    level: Int,
    buffer: Buffer,
    format: Texture.Format,
    type: Texture.Type,
) {
    setImage(engine, level, pixelBufferDescriptor(buffer, format, type))
}

/** Upload a 2D sub-rectangle at ([xOffset], [yOffset]) into mip [level] of this [Texture]. */
internal fun Texture.uploadImage(
    engine: Engine,
    level: Int,
    xOffset: Int,
    yOffset: Int,
    width: Int,
    height: Int,
    buffer: Buffer,
    format: Texture.Format,
    type: Texture.Type,
) {
    setImage(engine, level, xOffset, yOffset, width, height, pixelBufferDescriptor(buffer, format, type))
}

/**
 * Upload a 3D slice or cubemap face range ([zOffset] = starting face index, [depth] = face count,
 * e.g. `zOffset = 0`, `depth = 6` for all 6 faces packed contiguously) into mip [level].
 */
internal fun Texture.uploadImage(
    engine: Engine,
    level: Int,
    xOffset: Int,
    yOffset: Int,
    zOffset: Int,
    width: Int,
    height: Int,
    depth: Int,
    buffer: Buffer,
    format: Texture.Format,
    type: Texture.Type,
    callbackExecutor: Executor? = null,
    callback: Runnable? = null,
) {
    setImage(
        engine,
        level,
        xOffset,
        yOffset,
        zOffset,
        width,
        height,
        depth,
        pixelBufferDescriptor(buffer, format, type, callbackExecutor, callback),
    )
}

/**
 * Asynchronously read pixels from [renderTarget] into [buffer] on the Filament driver thread.
 * Invokes [onComplete] on [callbackExecutor] once the GPU readback finishes without stalling
 * the render thread.
 */
internal fun Renderer.readRenderTargetPixels(
    renderTarget: RenderTarget,
    xOffset: Int,
    yOffset: Int,
    width: Int,
    height: Int,
    buffer: ByteBuffer,
    format: Texture.Format,
    type: Texture.Type,
    callbackExecutor: Executor,
    onComplete: Runnable,
) {
    readPixels(
        renderTarget,
        xOffset,
        yOffset,
        width,
        height,
        pixelBufferDescriptor(buffer, format, type, callbackExecutor, onComplete),
    )
}
