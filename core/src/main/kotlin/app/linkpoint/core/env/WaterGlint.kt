package app.linkpoint.core.env

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * PBR water glint (design §6, water bullet; session 249, all-effects audit
 * E-4). Pinned official viewer cf58687 (full
 * cf5868712b8a6cad93f7bdca550206a318f6c7fa): the sun term is GGX
 * `pbrPunctual` (`indra/newview/app_settings/shaders/class1/deferred/
 * deferredUtil.glsl:457-517`) called from `class3/environment/waterF.glsl:
 * 321`, with `metallic = 1.0`, `perceptualRoughness = blurMultiplier`
 * (`waterF.glsl:289-291`), the C++ bind `fmaxf(0, blurMultiplier) * 2`
 * (`indra/newview/lldrawpoolwater.cpp:254` — the only `blurMultiplier`
 * occurrence in the pool), and the `specular` uniform bound as
 * `WATER_SPECULAR <- light_diffuse` in `renderPostDeferred` (the sun/moon
 * light colour, normalised then scaled by `1.5 + 6 * ground_proj_sq`).
 * There is NO Blinn-Phong exponent anywhere in the water path.
 *
 * The probe mip is the class3 formula (`class3/deferred/
 * reflectionProbeF.glsl:749-750`, `doProbeSample`: `lod =
 * (1.0-glossiness)*reflection_lods`, consumed via `textureLod` in
 * `tapRefMap`; `sampleReflectionProbesWater :781-791`, no automatic probes
 * for water, void probe always included). `class2/deferred/
 * reflectionProbeF.glsl` (81 lines) has NO lod at all — its water function
 * samples `texture(environmentMap, env_vec)` with no LOD (`:47-52`); that
 * is the probes-disabled form the trunk's W-3 env-map sample mirrors. The
 * trunk applies the class3 lod formula to its single cubemap anyway: the
 * trunk's cubemap mip chain IS the roughness chain (`DynamicCubemap`,
 * levels as roughness), so `textureLod(uEnvironmentMap, reflectDir,
 * roughness * (levels - 1))` with `levels - 1 = 6` for the 64px/7-level
 * cubemap; the analytic `atmosphereColor` fallback takes no lod.
 *
 * The shader-side port lives in `materials/water.mat` (GGX `pbrPunctual`
 * with the trunk's unlit 2.2-gamma pair for the `specular_linear`
 * linearisation, `uLightColor` for the `sunlit_linear` role, 1.0 for
 * shadow/atten). This file holds the pure CPU side: the bind, the lod, the
 * specular colour, the distance-flattened punctual normal, and a CPU
 * reference of the GGX spec term so the shader formula is pinned
 * numerically (`WaterGlintTest`).
 */
object WaterGlint {
    /** `pbrPunctual` roughness floor (`deferredUtil.glsl:468`). */
    const val ROUGHNESS_FLOOR = 8.0 / 255.0

    /**
     * The effective perceptual roughness: the C++ bind (`lldrawpoolwater.
     * cpp:254`) is `2 * max(0, blurMultiplier)`. The viewer puts no upper
     * clamp on it, but a perceptual roughness is definitionally 0..1 and
     * the trunk's probe-lod computation needs a bounded value, so the
     * trunk clamps to [0, 1] — a setting above 0.5 would saturate there
     * (recorded deviation; no stock water setting does).
     */
    fun glintRoughness(blurMultiplier: Double): Double = (2.0 * max(0.0, blurMultiplier)).coerceIn(0.0, 1.0)

    /**
     * The reflection-probe mip level (`reflectionProbeF.glsl:749`): `lod =
     * (1 - gloss) * reflection_lods` with `1 - gloss = roughness` and
     * `reflection_lods` the cubemap's max level, `levels - 1`.
     */
    fun probeLod(roughness: Double, levels: Int): Double {
        require(levels >= 1) { "cubemap levels must be >= 1, got $levels" }
        return roughness * (levels - 1)
    }

    /**
     * The viewer's `WATER_SPECULAR` (`lldrawpoolwater.cpp`
     * `renderPostDeferred`): `light_diffuse` normalised (only when its
     * length is > 0 — zero light stays zero) and scaled by `1.5 + 6 *
     * ground_proj_sq`, where `ground_proj_sq` is the squared horizontal
     * length of the NORMALISED light direction. So 1.5x overhead, 7.5x at
     * the horizon.
     */
    fun waterSpecular(lightDiffuse: DoubleArray, lightDirection: DoubleArray): DoubleArray {
        val len = sqrt(lightDiffuse[0] * lightDiffuse[0] + lightDiffuse[1] * lightDiffuse[1] + lightDiffuse[2] * lightDiffuse[2])
        if (len <= 0.0) return doubleArrayOf(0.0, 0.0, 0.0)
        val dirLen = sqrt(lightDirection[0] * lightDirection[0] + lightDirection[1] * lightDirection[1] + lightDirection[2] * lightDirection[2])
        val groundProjSq = if (dirLen > 0.0) {
            val x = lightDirection[0] / dirLen
            val y = lightDirection[1] / dirLen
            x * x + y * y
        } else {
            0.0
        }
        val scale = (1.5 + 6.0 * groundProjSq) / len
        return doubleArrayOf(lightDiffuse[0] * scale, lightDiffuse[1] * scale, lightDiffuse[2] * scale)
    }

    /**
     * The distance-flattened punctual normal (`waterF.glsl:321`):
     * `normalize(wavef + up * max(dist, 32.0) / 32.0 * (1.0 - vdu))`
     * with `vdu = clamp(-dot(viewVec, up) * 2, 0, 1)` (`:398`, `:411`),
     * `viewVec` the eye->surface vector and `up` the world +Z. In trunk
     * terms (`viewDir` is surface->camera, so `-viewDir` is the eye->
     * surface vector and `up = (0, 0, 1)`): `vdu = clamp(2 * viewDirZ, 0,
     * 1)`, `dist` the eye distance. Overhead (`viewDirZ = 1`) there is no
     * flattening; grazing (`viewDirZ = 0`) it grows with distance. The
     * viewer's `dist = max(dist, 5.0)` clamp (`:426`) does not affect the
     * factor (`max(dist, 32.0)` dominates), so it is not reproduced here.
     */
    fun punctualNormal(normal: DoubleArray, distance: Double, viewDirZ: Double): DoubleArray {
        val vdu = (2.0 * viewDirZ).coerceIn(0.0, 1.0)
        val factor = max(distance, 32.0) / 32.0 * (1.0 - vdu)
        val x = normal[0]
        val y = normal[1]
        val z = normal[2] + factor
        val len = sqrt(x * x + y * y + z * z)
        return doubleArrayOf(x / len, y / len, z / len)
    }

    /** One GGX punctual evaluation: the spec term and `nl` (`pbrPunctual`). */
    data class Punctual(val spec: DoubleArray, val nl: Double)

    /**
     * CPU reference of `pbrPunctual` (`deferredUtil.glsl:457-517`) for the
     * water case (`metallic = 1.0`, so `diffuseColor = 0` and the term is
     * purely specular): `specularColor` is the LINEAR specular colour
     * (`specular_linear`), `perceptualRoughness` the effective roughness,
     * `n`/`v`/`l` the flattened normal, surface->camera and surface->
     * light directions. Returns `spec = F * G * D / (4 * NdotL * NdotV)`
     * and `nl = NdotL`. The roughness floor (`:468`) applies here too.
     */
    fun pbrPunctualSpec(
        specularColor: DoubleArray,
        perceptualRoughness: Double,
        n: DoubleArray,
        v: DoubleArray,
        l: DoubleArray,
    ): Punctual {
        val rough = max(perceptualRoughness, ROUGHNESS_FLOOR)
        val alphaRoughness = rough * rough
        val reflectance = max(max(specularColor[0], specularColor[1]), specularColor[2])
        val reflectance90 = (reflectance * 25.0).coerceIn(0.0, 1.0)
        val h = norm(doubleArrayOf(l[0] + v[0], l[1] + v[1], l[2] + v[2]))
        val nDotL = dot(n, l).coerceIn(0.001, 1.0)
        val nDotV = kotlin.math.abs(dot(n, v)).coerceIn(0.001, 1.0)
        val nDotH = dot(n, h).coerceIn(0.0, 1.0)
        val vDotH = dot(v, h).coerceIn(0.0, 1.0)
        // Schlick Fresnel (pow 5 on 1 - VdotH).
        val fresnelPow = (1.0 - vDotH).pow(5.0)
        val f = DoubleArray(3) { specularColor[it] + (reflectance90 - specularColor[it]) * fresnelPow }
        // Smith-Schlick-GGX geometric occlusion.
        val r = alphaRoughness
        val attL = 2.0 * nDotL / (nDotL + sqrt(r * r + (1.0 - r * r) * (nDotL * nDotL)))
        val attV = 2.0 * nDotV / (nDotV + sqrt(r * r + (1.0 - r * r) * (nDotV * nDotV)))
        val g = attL * attV
        // GGX / Trowbridge-Reitz microfacet distribution.
        val roughnessSq = alphaRoughness * alphaRoughness
        val ff = (nDotH * roughnessSq - nDotH) * nDotH + 1.0
        val d = roughnessSq / (PI * ff * ff)
        val denom = 4.0 * nDotL * nDotV
        return Punctual(DoubleArray(3) { f[it] * g * d / denom }, nDotL)
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun norm(a: DoubleArray): DoubleArray {
        val len = sqrt(dot(a, a))
        return doubleArrayOf(a[0] / len, a[1] / len, a[2] / len)
    }
}
