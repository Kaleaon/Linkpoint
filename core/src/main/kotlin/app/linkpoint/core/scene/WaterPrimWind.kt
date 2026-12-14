package app.linkpoint.core.scene

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Killer Frost water prims, renderer-specific keys S/W/O (spec §3; Phase 5
 * track, step (c)+(d)): the :core wind/time resolution for prim water.
 * Pure — no Filament, no Android — so the app renderer just applies what
 * this returns, and the behaviour is pinned by WaterPrimWindTest.
 *
 * Trunk choices (the spec gives the keys and ranges but no formulas):
 * - **S (time scale, 0–4, default 1)** scales the elapsed time before it
 *   reaches the shader: `uTime = timeSeconds * S`. It moves every
 *   time-driven term in water.mat at once — the normal-map scroll
 *   (`t = uTime * 0.5`), the analytic four-wave phase (`uTime * phase`),
 *   and the displacer wake ripple (`sin(... - time * 3)`). S = 0 freezes
 *   the water; S = 2 doubles its animation rate.
 * - **O (wind rotation, degrees, default 0)** rotates the prim's wave
 *   directions in world frame, after the prim-yaw rotation that turns
 *   them from prim-local to world. Counterclockwise in XY viewed from
 *   +Z: O = 90 turns (1, 0) into (0, 1).
 * - **W (wind speed, 0.1–50, default 1)** scales the magnitude of the
 *   world-frame wave directions. In the normal-map path the scroll offset
 *   is `uWaveDir * t * coeff`, so a longer direction scrolls faster —
 *   W = 2 scrolls twice as fast. The analytic fallback keeps the fixed
 *   web-renderer wave tables (uDirection01/23), which are not the
 *   description's wave directions, so W and O move only the normal-mapped
 *   path; S moves both paths, through uTime.
 *
 * Missing keys fall back to the no-change defaults (S = 1, W = 1,
 * O = 0), so a prim without them renders exactly as before. Values are
 * coerced to the spec ranges here as well as in the parser, so the
 * resolver is safe on raw floats.
 */
object WaterPrimWind {

    /** One prim's wave directions after wind, plus its effective time scale. */
    data class Resolved(
        /** Large-wave scroll direction, world frame, yaw-then-wind rotated and W-scaled. */
        val largeDirection: FloatArray,
        /** Small-wave scroll direction, same treatment. */
        val smallDirection: FloatArray,
        /** Effective time scale (S, default 1). */
        val timeScale: Float,
    )

    /**
     * Resolve the shader's wave directions from the description's
     * prim-local ones ([largeLocal]/[smallLocal], spec §3 `w`/`v`).
     * [rotation] is the prim's world rotation (yaw for a finite box);
     * [windSpeed] (W), [windRotation] (O, degrees) and [timeScale] (S)
     * are the resolved description values (null = key absent).
     */
    fun resolve(
        largeLocal: FloatArray,
        smallLocal: FloatArray,
        rotation: Quat,
        windSpeed: Float?,
        windRotation: Float?,
        timeScale: Float?,
    ): Resolved {
        val speed = (windSpeed ?: 1f).coerceIn(0.1f, 50f)
        val angle = ((windRotation ?: 0f) * PI.toFloat() / 180f)
        val cosA = cos(angle)
        val sinA = sin(angle)
        return Resolved(
            largeDirection = windDirection(largeLocal, rotation, cosA, sinA, speed),
            smallDirection = windDirection(smallLocal, rotation, cosA, sinA, speed),
            timeScale = (timeScale ?: 1f).coerceIn(0f, 4f),
        )
    }

    /** Elapsed time scaled by S (null = key absent = 1, no change). */
    fun scaledTime(timeSeconds: Float, timeScale: Float?): Float =
        timeSeconds * (timeScale?.coerceIn(0f, 4f) ?: 1f)

    /**
     * One direction through the chain: prim-local → world (the prim's
     * yaw), then rotated by the wind angle, then scaled by the wind
     * speed. The shader scrolls on world XY, so only x/y survive.
     */
    private fun windDirection(
        local: FloatArray,
        rotation: Quat,
        cosA: Float,
        sinA: Float,
        speed: Float,
    ): FloatArray {
        val world = rotation.rotate(Vec3(local[0], local[1], 0f))
        val x = world.x * cosA - world.y * sinA
        val y = world.x * sinA + world.y * cosA
        return floatArrayOf(x * speed, y * speed)
    }
}
