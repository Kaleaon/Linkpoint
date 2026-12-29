package app.linkpoint.core.env

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Water fog — the underwater look for objects seen through water (design §6,
 * underwater bullet; session 247, all-effects audit E-4). Pinned official
 * viewer cf58687 (full cf5868712b8a6cad93f7bdca550206a318f6c7fa):
 * `indra/newview/app_settings/shaders/class1/environment/waterFogF.glsl`
 * (144 lines), `LLSettingsVOWater::applySpecial`
 * (`indra/newview/llsettingsvo.cpp:1063+`), `getModifiedWaterFogDensity`
 * (`indra/llinventory/llsettingswater.cpp:378-401`), `cameraUnderWater`
 * (`indra/newview/llviewercamera.cpp:700-721`), `DEFAULT_WATER_HEIGHT`
 * (`indra/llcommon/indra_constants.h:158`).
 *
 * The viewer's fog is an eye-space computation (`waterPlane` in eye space,
 * `pos` the eye-space fragment position). This port works in world space
 * (Z up, the trunk's convention): the eye→fragment ray replaces the
 * eye-space `pos`, the plane is `z = waterHeight`, and `waterPlane.w > 0`
 * (eye above) becomes the ray–plane intersection while the eye-below case
 * starts the ray at the eye — the same two branches as the viewer
 * (`waterFogF.glsl:91`: `int_v = waterPlane.w > 0.0 ? view *
 * waterPlane.w/es : vec3(0.0)`).
 *
 * Where the term lands in the trunk: because Filament disables view fog
 * underwater (`FilamentRenderPolicy.resolveViewFog`) and has no fullscreen
 * underwater fog pass, the trunk applies per-material world-space water fog in
 * `prim_blend.mat`, `prim_lit.mat`, `prim_lit_mask.mat`, `prim_lit_blend.mat`,
 * and `terrain.mat`; opaque unlit / HUD `prim.mat` carries no water fog term.
 * Above-water fragments are unchanged in the trunk (the viewer would run
 * `atmosFragLighting` there; the trunk has no such term — E-2 CLOSED).
 */
object WaterFog {
    /** The viewer's F constant (`waterFogF.glsl:111`, `F = 0.98`). */
    const val FOG_F = 0.98

    /** `WATER_FOG_LIGHT_CLAMP` (`llsettingsvo.h:149`, defined `llsettingsvo.cpp:916`). */
    const val WATER_FOG_LIGHT_CLAMP = 0.3

    /** `DEFAULT_WATER_HEIGHT` (`indra_constants.h:158`). */
    const val DEFAULT_WATER_HEIGHT = 20.0

    /**
     * Camera-below-water detection (`cameraUnderWater`, `llviewercamera.cpp:700-721`):
     * mirror pass or no region → false in the viewer; otherwise
     * `origin.z < region->getWaterHeight()`. The trunk has no mirror pass, so
     * this is just the height comparison. NOT ported: the viewer's
     * `updateCameraLocation` keeps the camera 0.2 m (`MIN_DIST_TO_WATER`)
     * above/below the surface — the trunk camera may sit exactly at the plane.
     */
    fun cameraUnderWater(eyeZ: Double, waterHeight: Double): Boolean = eyeZ < waterHeight

    /**
     * `getModifiedWaterFogDensity` (`llsettingswater.cpp:378-401`): above water
     * the raw density is returned unchanged; only when underwater AND
     * `fogMod > 0` does it modify — the modifier is clamped to [0,10]
     * (:384), the density is set to 1.0 if it is negative and the modifier
     * is non-integer (:394, BUG-233797/233798), then
     * `density = pow(density, fogMod)` (:398).
     */
    fun modifiedWaterFogDensity(density: Double, fogMod: Double, underwater: Boolean): Double {
        if (!underwater || fogMod <= 0.0) return density
        val mod = fogMod.coerceIn(0.0, 10.0)
        var d = density
        if (d < 0.0 && mod % 1.0 != 0.0) d = 1.0
        return d.pow(mod)
    }

    /** `waterFogKS = 1 / max(light_dir.z, 0.3)` (`llsettingsvo.cpp:1123`). */
    fun waterFogKS(lightDirZ: Double): Double = 1.0 / max(lightDirZ, WATER_FOG_LIGHT_CLAMP)

    /** The fog for one fragment: the linear fog colour scaled by L, and the D attenuation. */
    data class Fog(val rgb: DoubleArray, val alpha: Double)

    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun len(a: DoubleArray) = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
    private fun scale(a: DoubleArray, s: Double) = doubleArrayOf(a[0] * s, a[1] * s, a[2] * s)
    private fun add(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])

    /**
     * `getWaterFogViewNoClip`, ported to world space (`waterFogF.glsl:40-73`).
     * `fragPos`/`eyePos` are world-space positions (Z up); `density` is the
     * (already modified) fog density; `ks` is `waterFogKS`; `fogColor` is the
     * parsed sRGB fog colour — it is linearised here, exactly as the viewer
     * does (`srgb_to_linear(kc.rgb)` at :73). Returns the linear fog colour
     * times L, and D — the caller multiplies the fragment colour by D and
     * adds the fog rgb (`applyWaterFogViewLinearNoClip` :94-100).
     *
     * World-space reading of the eye-space original: `view = normalize(pos)`
     * is the eye→fragment ray; `es = -(dot(view, waterPlane.xyz))` is
     * `-view.z` for the world up normal; `e0 = max(-waterPlane.w, 0)` is the
     * eye depth below the surface, `max(waterHeight - eyeZ, 0)`; `int_v` is
     * the ray–plane intersection when the eye is above, the eye itself when
     * below; `depth` is the length from that entry point to the fragment and
     * `l = max(depth, 0.1)`.
     */
    fun waterFogViewNoClip(
        fragPos: DoubleArray,
        eyePos: DoubleArray,
        waterHeight: Double,
        density: Double,
        ks: Double,
        fogColor: DoubleArray,
    ): Fog {
        val view = scale(sub(fragPos, eyePos), 1.0 / len(sub(fragPos, eyePos)))
        val es = -view[2]
        val e0 = max(waterHeight - eyePos[2], 0.0)
        val intV = if (eyePos[2] < waterHeight) {
            eyePos.copyOf()
        } else {
            add(eyePos, scale(view, (waterHeight - eyePos[2]) / view[2]))
        }
        val depth = len(sub(fragPos, intV))
        val l = max(depth, 0.1)
        val kd = density
        val f = FOG_F
        val t1 = -kd * f.pow(ks * e0)
        val t2 = kd + ks * es
        val inscatter = if (abs(t2) < 1e-4) {
            t1 * l * ln(f)
        } else {
            val t3 = f.pow(t2 * l) - 1.0
            t1 / t2 * t3
        }
        val light = inscatter.coerceIn(0.0, 1.0).pow(1.0 / 1.7)
        val d = FOG_F.pow(l * kd)
        val linear = doubleArrayOf(
            DynamicSH.srgbToLinear(fogColor[0]),
            DynamicSH.srgbToLinear(fogColor[1]),
            DynamicSH.srgbToLinear(fogColor[2]),
        )
        return Fog(doubleArrayOf(linear[0] * light, linear[1] * light, linear[2] * light), d)
    }

    /**
     * `applyWaterFogViewLinear` (`waterFogF.glsl:103-110`): a fragment above
     * the water plane is returned unchanged; below it the NoClip fog applies
     * (`color.rgb *= D; color.rgb += fogLinear * L`). `color` is the
     * fragment colour in the caller's working space; the fog rgb is linear,
     * as the viewer computes it.
     */
    fun applyWaterFog(
        color: DoubleArray,
        fragPos: DoubleArray,
        eyePos: DoubleArray,
        waterHeight: Double,
        density: Double,
        ks: Double,
        fogColor: DoubleArray,
    ): DoubleArray {
        if (fragPos[2] > waterHeight) return color.copyOf()
        val fog = waterFogViewNoClip(fragPos, eyePos, waterHeight, density, ks, fogColor)
        return doubleArrayOf(
            color[0] * fog.alpha + fog.rgb[0],
            color[1] * fog.alpha + fog.rgb[1],
            color[2] * fog.alpha + fog.rgb[2],
        )
    }
}
