package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Punctual (local) light parameters (design §6, E-3; pinned official viewer
 * cf58687, `llprimitive.h` / `llprimitive.cpp` / `pipeline.cpp`, 1-indexed
 * raw lines — read directly, not from the browser capture, whose
 * pack/unpack order and size claims were wrong).
 *
 * A light is an ExtraParams entry in ObjectUpdate, not a separate field:
 * `PARAMS_LIGHT = 0x20` (16 bytes) and `PARAMS_LIGHT_IMAGE = 0x40`
 * (28 bytes) — `llprimitive.h:194,198`; `isValid` requires exactly those
 * sizes (`llprimitive.cpp:3180-3223`).
 *
 * Wire layout of PARAMS_LIGHT (`LLLightParams::pack`, `llprimitive.cpp:3248-3263`):
 * colour as 4×U8 (LLColor4U — linear colour, alpha = intensity; there is NO
 * separate intensity field), then radius, CUTOFF, falloff as little-endian
 * F32 — note the order is radius, cutoff, falloff, not radius, falloff,
 * cutoff. `unpack` (`:3267-3300`) reads the same order and routes every
 * scalar through its setter, so wire values ARE clamped to the MIN/MAX
 * bounds on receipt (radius 0/20, falloff 0/2, cutoff 0/180); this parser
 * mirrors that clamping.
 *
 * Two default layers, do not conflate: the `LLLightParams` constructor
 * defaults (white, intensity 1, radius 10, falloff 0.75, cutoff 0 —
 * `llprimitive.cpp:3230-3245`) and the `LIGHT_DEFAULT_*` constants
 * (radius 5, falloff 1, cutoff 0 — `llprimitive.cpp:138-154`), which are
 * the Build-floater initial values.
 *
 * PARAMS_LIGHT_IMAGE (`LLLightImageParams::pack/unpack`,
 * `llprimitive.cpp:4119-4144`): projection-texture UUID (most-significant
 * byte first) followed by (fov, focus, ambiance) as little-endian F32.
 * Constructor default mParams = (π/2, 0, 0) (`:4108-4116`). A light is a
 * spot iff it has a projection texture (`isLightSpotlight` =
 * `mLightTexture.notNull()`).
 */
const val PARAMS_LIGHT = 0x20
const val PARAMS_LIGHT_IMAGE = 0x40

const val LIGHT_MIN_RADIUS = 0f
const val LIGHT_DEFAULT_RADIUS = 5f
const val LIGHT_MAX_RADIUS = 20f
const val LIGHT_MIN_FALLOFF = 0f
const val LIGHT_DEFAULT_FALLOFF = 1f
const val LIGHT_MAX_FALLOFF = 2f
const val LIGHT_MIN_CUTOFF = 0f
const val LIGHT_DEFAULT_CUTOFF = 0f
const val LIGHT_MAX_CUTOFF = 180f

/** Closest-lights cap, non-deferred mode only (`pipeline.cpp:10356`). */
const val MAX_LOCAL_LIGHTS = 6

/** Candidate gate (`pipeline.cpp:10345`, `RenderLocalLightCount` default). */
const val LOCAL_LIGHT_COUNT_DEFAULT = 256

/** Falloff multiplier passed to the shaders in deferred mode (pipeline.cpp const). */
const val DEFERRED_LIGHT_FALLOFF = 0.5f

/** Deferred light-size scale: size = radius × 1.5 (forward path: × 1.0). */
const val DEFERRED_LIGHT_SIZE_SCALE = 1.5f

/** Intensity below which `calc_light_dist` excludes the light (`pipeline.cpp:10286`). */
const val LIGHT_MIN_INTENSITY = 0.001f

private fun readF32Le(data: ByteArray, p: Int): Float {
    val bits = (data[p].toLong() and 0xFF) or
        ((data[p + 1].toLong() and 0xFF) shl 8) or
        ((data[p + 2].toLong() and 0xFF) shl 16) or
        ((data[p + 3].toLong() and 0xFF) shl 24)
    return java.lang.Float.intBitsToFloat(bits.toInt())
}

private fun writeF32Le(out: ByteArray, p: Int, v: Float) {
    val bits = java.lang.Float.floatToRawIntBits(v)
    out[p] = (bits and 0xFF).toByte()
    out[p + 1] = ((bits ushr 8) and 0xFF).toByte()
    out[p + 2] = ((bits ushr 16) and 0xFF).toByte()
    out[p + 3] = ((bits ushr 24) and 0xFF).toByte()
}

private fun readUuid(data: ByteArray, p: Int): UUID {
    var msb = 0L
    var lsb = 0L
    for (i in 0 until 8) msb = (msb shl 8) or (data[p + i].toLong() and 0xFF)
    for (i in 8 until 16) lsb = (lsb shl 8) or (data[p + i].toLong() and 0xFF)
    return UUID(msb, lsb)
}

private fun writeUuid(out: ByteArray, p: Int, id: UUID) {
    var msb = id.mostSignificantBits
    var lsb = id.leastSignificantBits
    for (i in 7 downTo 0) {
        out[p + i] = (msb and 0xFF).toByte()
        msb = msb ushr 8
    }
    for (i in 15 downTo 8) {
        out[p + i] = (lsb and 0xFF).toByte()
        lsb = lsb ushr 8
    }
}

data class LightParams(
    /** Linear colour, 0..1 (wire: U8 channel / 255). */
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Colour alpha = intensity (viewer: no separate intensity field). */
    val intensity: Float,
    val radius: Float,
    val falloff: Float,
    val cutoff: Float,
) {
    companion object {
        /** `LLLightParams` constructor defaults (white, 1, 10, 0.75, 0). */
        val DEFAULT = LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f)

        /**
         * Parse a PARAMS_LIGHT (0x20) payload: 4×U8 colour, then radius,
         * cutoff, falloff as little-endian F32. Null when fewer than 16
         * bytes (the viewer's `isValid` requires size 16; a malformed
         * block is dropped, never fatal to the object update). Scalars are
         * clamped to the viewer's MIN/MAX bounds, as `unpack` does through
         * the setters.
         */
        fun parse(data: ByteArray): LightParams? {
            if (data.size < 16) return null
            return LightParams(
                colorR = (data[0].toInt() and 0xFF) / 255f,
                colorG = (data[1].toInt() and 0xFF) / 255f,
                colorB = (data[2].toInt() and 0xFF) / 255f,
                intensity = (data[3].toInt() and 0xFF) / 255f,
                radius = readF32Le(data, 4).coerceIn(LIGHT_MIN_RADIUS, LIGHT_MAX_RADIUS),
                cutoff = readF32Le(data, 8).coerceIn(LIGHT_MIN_CUTOFF, LIGHT_MAX_CUTOFF),
                falloff = readF32Le(data, 12).coerceIn(LIGHT_MIN_FALLOFF, LIGHT_MAX_FALLOFF),
            )
        }
    }

    /** Encode the 16-byte PARAMS_LIGHT payload (inverse of [parse]). */
    fun encode(): ByteArray {
        val out = ByteArray(16)
        out[0] = ((colorR.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        out[1] = ((colorG.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        out[2] = ((colorB.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        out[3] = ((intensity.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        writeF32Le(out, 4, radius)
        writeF32Le(out, 8, cutoff)
        writeF32Le(out, 12, falloff)
        return out
    }
}

data class LightImageParams(
    val texture: UUID,
    /** Projection field of view (radians; constructor default π/2). */
    val fov: Float,
    val focus: Float,
    val ambiance: Float,
) {
    /** A light is a spot iff it has a projection texture (non-null UUID). */
    val isSpotlight: Boolean get() = texture.mostSignificantBits != 0L || texture.leastSignificantBits != 0L

    companion object {
        val DEFAULT = LightImageParams(UUID(0, 0), Math.PI.toFloat() / 2f, 0f, 0f)

        /**
         * Parse a PARAMS_LIGHT_IMAGE (0x40) payload: texture UUID, then
         * fov, focus, ambiance as little-endian F32. Null when fewer than
         * 28 bytes (the viewer's `isValid` requires size 28).
         */
        fun parse(data: ByteArray): LightImageParams? {
            if (data.size < 28) return null
            return LightImageParams(
                texture = readUuid(data, 0),
                fov = readF32Le(data, 16),
                focus = readF32Le(data, 20),
                ambiance = readF32Le(data, 24),
            )
        }
    }

    /** Encode the 28-byte PARAMS_LIGHT_IMAGE payload (inverse of [parse]). */
    fun encode(): ByteArray {
        val out = ByteArray(28)
        writeUuid(out, 0, texture)
        writeF32Le(out, 16, fov)
        writeF32Le(out, 20, focus)
        writeF32Le(out, 24, ambiance)
        return out
    }
}

/**
 * `calcLegacyDistanceAttenuation` (`class1/deferred/deferredUtil.glsl:173`,
 * 1-indexed raw): dist_atten = 1 − clamp((distance+falloff)/(1+falloff), 0, 1),
 * squared, ×2.0. [distance] is the NORMALISED distance (lightDist / size).
 */
fun legacyDistanceAttenuation(distance: Float, falloff: Float): Float {
    val t = 1f - ((distance + falloff) / (1f + falloff)).coerceIn(0f, 1f)
    return t * t * 2f
}

/** Deferred light size = radius × 1.5; forward path size = radius. */
fun lightSize(radius: Float, deferred: Boolean): Float = radius * if (deferred) DEFERRED_LIGHT_SIZE_SCALE else 1f

/** One light the scene knows about, as [selectNearbyLights] sees it. */
data class LightCandidate(
    val localId: Long,
    val position: Vec3,
    val params: LightParams,
    /** Drawable ACTIVE in the viewer: the light is moving. */
    val isMoving: Boolean = false,
    /** The light's object is selected in the build floater. */
    val isSelected: Boolean = false,
    /** Render rotation (world space); the spot direction is rotation × (0,0,−1). */
    val rotation: Quat = Quat.IDENTITY,
    /** Projection block; non-null with a texture id ⟺ a spot light. */
    val lightImage: LightImageParams? = null,
)

data class NearbyLight(
    val localId: Long,
    val position: Vec3,
    val params: LightParams,
    /** Viewer distance: 0 when the camera is inside the volume or the light is selected. */
    val distance: Float,
    /** Render rotation, carried through for the spot direction ([resolveFilamentLights]). */
    val rotation: Quat = Quat.IDENTITY,
    /** Projection block, carried through for the spot cone ([resolveFilamentLights]). */
    val lightImage: LightImageParams? = null,
)

/**
 * `calc_light_dist` (`pipeline.cpp:10280`, 1-indexed raw): intensity below
 * 0.001 → [maxDist] (excluded); selected → 0 (highest priority); otherwise
 * `max(|renderPos − cam| − radius, 0)`, with a moving light getting a
 * further `radius*0.25` shaved off that surface distance. The trunk has no
 * render position (interpolated between updates), so the last decoded
 * object position stands in for it.
 */
fun lightDistance(
    params: LightParams,
    position: Vec3,
    cameraPos: Vec3,
    isMoving: Boolean,
    isSelected: Boolean,
    maxDist: Float,
): Float {
    if (params.intensity < LIGHT_MIN_INTENSITY) return maxDist
    if (isSelected) return 0f
    var dist = max((position - cameraPos).length() - params.radius, 0f)
    if (isMoving) dist = max(dist - params.radius * 0.25f, 0f)
    return dist
}

/**
 * `calcNearbyLights` (`pipeline.cpp:10327`, 1-indexed raw), pure candidate
 * selection without the viewer's frame state: `RenderLocalLightCount`
 * below 1 → no lights; maxDist = `RenderFarClip` when deferred, else
 * `min(RenderFarClip, LIGHT_MAX_RADIUS*4)`; candidates are the lights
 * with distance < maxDist, closest first. The 6-cap (`MAX_LOCAL_LIGHTS`)
 * applies ONLY in non-deferred mode — in deferred mode the viewer inserts
 * every in-range light into `mNearbyLights` and additionally batches the rest
 * of `mLightSet` through the fullscreen multi-light passes. The
 * `LIGHT_FADE_TIME` fade in/out is modelled in [LightFade.kt]
 * (`NearbyLightFader`, frame state over this distance rule). NOT modelled
 * here: the already-nearby preference, attachment/HUD/complex-avatar
 * exclusions.
 */
fun selectNearbyLights(
    candidates: List<LightCandidate>,
    cameraPos: Vec3,
    farClip: Float,
    deferred: Boolean,
    localLightCount: Int = LOCAL_LIGHT_COUNT_DEFAULT,
): List<NearbyLight> {
    if (localLightCount < 1) return emptyList()
    val maxDist = if (deferred) farClip else min(farClip, LIGHT_MAX_RADIUS * 4f)
    val scored = candidates.mapNotNull { c ->
        val d = lightDistance(c.params, c.position, cameraPos, c.isMoving, c.isSelected, maxDist)
        if (d < maxDist) NearbyLight(c.localId, c.position, c.params, d, c.rotation, c.lightImage) else null
    }.sortedBy { it.distance }
    return if (deferred) scored else scored.take(MAX_LOCAL_LIGHTS)
}
