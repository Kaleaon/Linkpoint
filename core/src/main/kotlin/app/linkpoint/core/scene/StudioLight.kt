package app.linkpoint.core.scene

import kotlin.math.ln
import kotlin.math.pow

/**
 * Client-only studio portrait light placement, in camera space (meters from
 * the camera eye; forward is toward the subject). The light exists only in
 * this viewer's renderer — it is never sent to the grid, never becomes a
 * prim, and other residents never see it.
 */
enum class StudioLightPlacement(
    val label: String,
    val rightMeters: Float,
    val upMeters: Float,
    val forwardMeters: Float,
) {
    KEY("Key", 1.2f, 0.6f, 0.5f),
    FILL("Fill", -1.2f, 0.2f, 0.5f),
    FRONT("Front", 0f, 0.3f, 0.3f),
    OVERHEAD("Overhead", 0f, 2.0f, 1.0f),
}

/** User-facing studio light settings, persisted with the cinematic look. */
data class StudioLightState(
    val enabled: Boolean = false,
    val placement: StudioLightPlacement = StudioLightPlacement.KEY,
    val intensityCandela: Float = DEFAULT_INTENSITY_CANDELA,
    val colorTemperatureKelvin: Float = DEFAULT_COLOR_TEMPERATURE_KELVIN,
) {
    /** Client-only invariant: a studio light is local render state, never grid state. */
    val isClientOnly: Boolean get() = true

    fun sanitized(): StudioLightState = StudioLightState(
        enabled = enabled,
        placement = placement,
        intensityCandela = intensityCandela.finiteOr(DEFAULT_INTENSITY_CANDELA)
            .coerceIn(0f, MAX_INTENSITY_CANDELA),
        colorTemperatureKelvin = colorTemperatureKelvin.finiteOr(DEFAULT_COLOR_TEMPERATURE_KELVIN)
            .coerceIn(MIN_COLOR_TEMPERATURE_KELVIN, MAX_COLOR_TEMPERATURE_KELVIN),
    )

    companion object {
        val DEFAULT = StudioLightState()
        const val DEFAULT_INTENSITY_CANDELA = 60f
        const val MAX_INTENSITY_CANDELA = 240f
        const val DEFAULT_COLOR_TEMPERATURE_KELVIN = 5600f
        const val MIN_COLOR_TEMPERATURE_KELVIN = 2200f
        const val MAX_COLOR_TEMPERATURE_KELVIN = 7500f

        /** Intensity ceiling while the device is thermally throttling. */
        const val THERMAL_CAP_CANDELA = 40f

        /** Filament point-light falloff distance for the studio light. */
        const val FALLOFF_METERS = 12f

        private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback
    }
}

/** Resolved punctual-light spec ready for a Filament point light entity. */
data class ResolvedStudioLight(
    val position: Vec3,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Effective intensity after any thermal cap. */
    val intensityCandela: Float,
    /** Intensity the user asked for, before the thermal cap. */
    val requestedIntensityCandela: Float,
    val falloffMeters: Float,
    /** True when thermal throttling reduced the effective intensity. */
    val thermallyCapped: Boolean,
)

/** Pure-Kotlin studio light resolver: placement, color temperature, thermal cap. */
object StudioLight {

    /**
     * Resolve [state] against the camera basis, or null when the light is
     * off (disabled or zero intensity) and no entity should exist.
     * [forward] and [up] need not be unit length; a degenerate basis
     * (zero forward, or up parallel to forward) also resolves to null
     * rather than placing a light at a NaN position.
     */
    fun resolve(
        state: StudioLightState,
        eye: Vec3,
        forward: Vec3,
        up: Vec3,
        thermalThrottling: Boolean,
    ): ResolvedStudioLight? {
        val safe = state.sanitized()
        if (!safe.enabled || safe.intensityCandela <= 0f) return null
        val fwd = forward.normalizedOrNull() ?: return null
        // Camera right = forward x up (Z-up world: +X forward, +Z up -> -Y right).
        val right = cross(fwd, up).normalizedOrNull() ?: return null
        val trueUp = cross(right, fwd)
        val p = safe.placement
        val position = Vec3(
            eye.x + right.x * p.rightMeters + trueUp.x * p.upMeters + fwd.x * p.forwardMeters,
            eye.y + right.y * p.rightMeters + trueUp.y * p.upMeters + fwd.y * p.forwardMeters,
            eye.z + right.z * p.rightMeters + trueUp.z * p.upMeters + fwd.z * p.forwardMeters,
        )
        val (r, g, b) = colorTemperatureToRgb(safe.colorTemperatureKelvin)
        val effective = if (thermalThrottling) {
            minOf(safe.intensityCandela, StudioLightState.THERMAL_CAP_CANDELA)
        } else {
            safe.intensityCandela
        }
        return ResolvedStudioLight(
            position = position,
            colorR = r,
            colorG = g,
            colorB = b,
            intensityCandela = effective,
            requestedIntensityCandela = safe.intensityCandela,
            falloffMeters = StudioLightState.FALLOFF_METERS,
            thermallyCapped = effective < safe.intensityCandela,
        )
    }

    /**
     * Black-body color temperature to linear-ish RGB in 0..1 (Tanner Helland
     * approximation, max channel normalized to 1). Warm at low Kelvin,
     * neutral near 6600 K, cool blue above.
     */
    fun colorTemperatureToRgb(kelvin: Float): Triple<Float, Float, Float> {
        val temp = (if (kelvin.isFinite()) kelvin else StudioLightState.DEFAULT_COLOR_TEMPERATURE_KELVIN)
            .coerceIn(1000f, 12000f) / 100f
        val r = if (temp <= 66f) {
            255f
        } else {
            329.698727446f * (temp - 60f).pow(-0.1332047592f)
        }
        val g = if (temp <= 66f) {
            99.4708025861f * ln(temp) - 161.1195681661f
        } else {
            288.1221695283f * (temp - 60f).pow(-0.0755148492f)
        }
        val b = when {
            temp >= 66f -> 255f
            temp <= 19f -> 0f
            else -> 138.5177312231f * ln(temp - 10f) - 305.0447927307f
        }
        val rc = r.coerceIn(0f, 255f)
        val gc = g.coerceIn(0f, 255f)
        val bc = b.coerceIn(0f, 255f)
        val maxChannel = maxOf(rc, gc, bc).coerceAtLeast(1f)
        return Triple(rc / maxChannel, gc / maxChannel, bc / maxChannel)
    }

    private fun cross(a: Vec3, b: Vec3): Vec3 = Vec3(
        a.y * b.z - a.z * b.y,
        a.z * b.x - a.x * b.z,
        a.x * b.y - a.y * b.x,
    )

    private fun Vec3.normalizedOrNull(): Vec3? {
        val len = kotlin.math.sqrt(x * x + y * y + z * z)
        if (!len.isFinite() || len < 1e-6f) return null
        return Vec3(x / len, y / len, z / len)
    }
}
