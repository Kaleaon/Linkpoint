package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Screen-space refraction (Killer Frost water prims, spec §3 R/D/P; Phase 5
 * track, step (c)+(d)): water.mat samples the RefractionPass texture — the
 * scene behind the water, water entities excluded — with the resolved R/D/P
 * offset, instead of the analytic fog tint.
 *
 * Trunk translation, pinned here (the spec gives the keys and ranges but no
 * formulas; the resolved plan comes from WaterPrimRefraction):
 *
 * - the fragment's screen UV is where this water fragment lands on screen
 *   (`getNormalizedViewportCoord()`), so the sample is the scene behind the
 *   surface at that point, offset by the wave normal: SIMPLE mode offsets by
 *   `normal.xy *` the resolved scale (a above the surface, b below it);
 *   IOR mode refracts the view ray by Snell's law (`refract(-viewDir,
 *   normal, eta)` — eta 1/1.33 above, 1.33 below) and offsets by the
 *   refracted ray's xy, falling back to the wave normal on total internal
 *   reflection (refract returns the zero vector);
 * - dispersion samples the three channels at the resolver's spread
 *   (1 + P, 1, 1 - P), so P = 0 samples all channels together and P = 1
 *   spreads red and blue around green;
 * - the sample is the scene WITHOUT water fog, so it is fogged toward the
 *   analytic tint by the refracted ray's path through the water column:
 *   `1 - exp(-fogDensity * 0.6 * D)`, the same exponential shape and the
 *   same 0.6 fog-path constant as the opacity term, with the resolved
 *   depth D in place of the view-path length — murky water (or a deep D)
 *   keeps the analytic tint, clear shallow water shows the scene;
 * - the whole block is gated on `uUseRefraction` (0 until the first bind
 *   lands), and the caustics modulation below still applies to the sampled
 *   colour; the fresnel mix with the sky reflection, the glint and the
 *   opacity alpha are unchanged.
 *
 * Known unverified points (no device run yet, recorded in the .mat
 * comment): the refraction texture is sampled raw — the refraction
 * View runs post-processing OFF (RefractionPass disables it, so no
 * ACES_LEGACY grade or FXAA on the half-res target) and the main view
 * never tone-maps the sample either — and the transparent blend still
 * composites the live framebuffer behind the surface under the sampled
 * colour. The materials
 * dir is passed as `-Dlinkpoint.materials.dir=<repo>/materials` by the
 * sandbox verify script; Gradle runs resolve it relative to the module
 * dir (`../materials`) or the repo root (`materials`). The underwater
 * variant (underwater.mat) has no surface to refract through and does
 * not consume R/D/P.
 */
class WaterRefractionMaterialTest {

    private fun materialsDir(): File {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("materials"),
            File("../materials"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found; tried: ${candidates.joinToString()}")
    }

    private fun mat(name: String): String {
        val f = File(materialsDir(), name)
        assertTrue("$name missing under ${materialsDir()}", f.isFile)
        return f.readText()
    }

    private val src get() = mat("water.mat")

    private fun renderer(name: String): String {
        // Resolved from the materials dir's parent (the repo root) in both
        // the sandbox and Gradle layouts.
        val f = File(
            materialsDir().parentFile,
            "app/src/main/kotlin/app/linkpoint/viewer/world/$name",
        )
        assertTrue("$name found under ${materialsDir().parentFile}", f.isFile)
        return f.readText()
    }

    @Test fun refractionUniformsDeclared() {
        assertTrue(
            "uRefractionMap declared as sampler2d",
            src.contains("{ type : sampler2d, name : uRefractionMap },"),
        )
        assertTrue(
            "uUseRefraction declared as float with default 0.0",
            src.contains("{ type : float,  name : uUseRefraction, default : 0.0 },"),
        )
        assertTrue(
            "uRefractionOffset declared as float with default 0.0",
            src.contains("{ type : float,  name : uRefractionOffset, default : 0.0 },"),
        )
        assertTrue(
            "uRefractionEta declared as float with default 0.0",
            src.contains("{ type : float,  name : uRefractionEta, default : 0.0 },"),
        )
        assertTrue(
            "uRefractionDispersion declared as float with default 0.0",
            src.contains("{ type : float,  name : uRefractionDispersion, default : 0.0 },"),
        )
        assertTrue(
            "uRefractionDepth declared as float with default 1.0",
            src.contains("{ type : float,  name : uRefractionDepth, default : 1.0 }"),
        )
    }

    @Test fun refractionSampleUsesScreenUv() {
        // The sample coordinate is the fragment's own screen position —
        // the refraction texture holds the scene from this camera.
        assertTrue(
            "screen UV from getNormalizedViewportCoord",
            src.contains("vec2 refractUv = getNormalizedViewportCoord().xy;"),
        )
    }

    @Test fun simpleModeOffsetsByWaveNormal() {
        // SIMPLE mode: the offset direction is the post-wake wave normal.
        assertTrue(
            "offset direction defaults to the wave normal",
            src.contains("vec2 offsetDir = normal.xy;"),
        )
        assertTrue(
            "green channel sampled at the clamped base offset",
            src.contains("vec2 uvG = uvToRenderTargetUV(clamp(refractUv + offsetDir * refractOff, vec2(0.002), vec2(0.998)));") &&
                src.contains("sampled.g = texture(materialParams_uRefractionMap, uvG).g;"),
        )
    }

    @Test fun iorModeRefractsViewRay() {
        // IOR mode: Snell's law on the view ray; the zero vector on total
        // internal reflection falls back to the wave normal.
        assertTrue(
            "IOR path refracts the view ray",
            src.contains("vec3 refr = refract(-viewDir, normal, materialParams.uRefractionEta);"),
        )
        assertTrue(
            "zero refracted ray falls back to the wave normal",
            src.contains("if (dot(refr, refr) > 0.0001) offsetDir = refr.xy;"),
        )
    }

    @Test fun dispersionSpreadsChannels() {
        // Per-channel spread (1 + P, 1, 1 - P) — the resolver's
        // channelScales, applied at the sample.
        assertTrue(
            "red channel sampled at clamped (1 + P) the offset",
            src.contains("vec2 uvR = uvToRenderTargetUV(clamp(refractUv + offsetDir * refractOff * (1.0 + refractDisp), vec2(0.002), vec2(0.998)));") &&
                src.contains("sampled.r = texture(materialParams_uRefractionMap, uvR).r;"),
        )
        assertTrue(
            "blue channel sampled at clamped (1 - P) the offset",
            src.contains("vec2 uvB = uvToRenderTargetUV(clamp(refractUv + offsetDir * refractOff * (1.0 - refractDisp), vec2(0.002), vec2(0.998)));") &&
                src.contains("sampled.b = texture(materialParams_uRefractionMap, uvB).b;"),
        )
    }

    @Test fun depthFogsSampleTowardAnalyticTint() {
        // The sample is fogged toward the analytic tint by the refracted
        // ray's path through the water column (resolved depth D).
        assertTrue(
            "fog factor from density and depth",
            src.contains("float refractFog = 1.0 - exp(-materialParams.uFogDensity * 0.6 * max(materialParams.uRefractionDepth, 0.01));"),
        )
        assertTrue(
            "sample mixed toward the analytic tint by the fog factor",
            src.contains("refracted = mix(sampled, refracted, refractFog);"),
        )
    }

    @Test fun refractionBlockOrdering() {
        // The block runs after the analytic refracted colour is defined
        // (it replaces it) and before the caustics modulation (which
        // still applies to the sampled colour).
        val refractedAt = src.indexOf("vec3 refracted = clamp(fogLinear")
        val blockAt = src.indexOf("if (materialParams.uUseRefraction > 0.5) {")
        val causticAt = src.indexOf("refracted *= 1.0 + materialParams.uCaustics * 0.1 * caustic;")
        assertTrue("refracted colour present", refractedAt >= 0)
        assertTrue("refraction block present", blockAt >= 0)
        assertTrue("caustics modulation present", causticAt >= 0)
        assertTrue("refraction block after the analytic refracted colour", refractedAt < blockAt)
        assertTrue("caustics modulation after the refraction block", blockAt < causticAt)
    }

    @Test fun useRefractionReadInExactlyOnePlace() {
        // One gate — the block's if — and no other consumer in water.mat.
        val uses = Regex("materialParams\\.uUseRefraction").findAll(src).count()
        assertTrue("uUseRefraction read exactly once (the block gate), found $uses", uses == 1)
    }

    @Test fun sharedDriverBindsAndResolvesRefraction() {
        val d = renderer("WaterMaterialDriver.kt")
        assertTrue(
            "shared driver binds the refraction texture",
            d.contains("fun bindRefractionMap(texture: Texture?)"),
        )
        assertTrue(
            "shared driver gates refraction bind with resolveEnvironmentMapBind",
            d.contains("resolveEnvironmentMapBind(texture, appliedRefractionMap)"),
        )
        assertTrue(
            "shared driver resolves the plan per sync",
            d.contains("WaterPrimRefraction.resolve("),
        )
        assertTrue(
            "shared driver sets uRefractionOffset from the plan",
            d.contains("waterMi.setParameter(\"uRefractionOffset\", refraction.offsetScale)"),
        )
        assertTrue(
            "shared driver sets uRefractionEta from the plan",
            d.contains("waterMi.setParameter(\"uRefractionEta\", refraction.eta ?: 0f)"),
        )
        assertTrue(
            "shared driver sets uRefractionDispersion from the plan",
            d.contains("waterMi.setParameter(\"uRefractionDispersion\", refraction.dispersion)"),
        )
        assertTrue(
            "shared driver sets uRefractionDepth from the plan",
            d.contains("waterMi.setParameter(\"uRefractionDepth\", refraction.depthMeters)"),
        )
    }

    @Test fun primRendererBindsAndResolvesRefraction() {
        val r = renderer("WaterPrimRenderer.kt")
        assertTrue(
            "prim renderer binds the refraction texture",
            r.contains("fun bindRefractionMap(texture: Texture?)"),
        )
        assertTrue(
            "prim renderer delegates refraction binds to WaterMaterialDriver",
            r.contains("pw.water.bindRefractionMap(texture)"),
        )
        assertTrue(
            "prim renderer delegates refraction uniforms to WaterMaterialDriver",
            r.contains("refractionAbove = p.refractionAbove") &&
                r.contains("refractionBelow = p.refractionBelow") &&
                r.contains("refractionMode = p.refractionMode") &&
                r.contains("refractionDepth = p.refractionDepth") &&
                r.contains("dispersion = p.dispersion"),
        )
    }

    @Test fun regionRendererBindsAndResolvesRefraction() {
        val r = renderer("EnvironmentRenderer.kt")
        assertTrue(
            "region renderer binds the refraction texture",
            r.contains("fun bindRefractionMap(texture: Texture?)"),
        )
        assertTrue(
            "region renderer delegates refraction binds to WaterMaterialDriver",
            r.contains("waterDriver.bindRefractionMap(texture)"),
        )
        assertTrue(
            "region renderer delegates refraction scales to WaterMaterialDriver",
            r.contains("refractionAbove = w.scaleAbove.toFloat()") &&
                r.contains("refractionBelow = w.scaleBelow.toFloat()"),
        )
    }

    @Test fun refractionPassDisablesPostProcessing() {
        // The pass renders into a half-res offscreen target that
        // water.mat samples raw: Filament's default post-processing
        // would grade it with ACES_LEGACY (+ FXAA) while the
        // directly-visible scene never gets that grade. The main View
        // and the HUD view disable it for the same reason; LINEAR would
        // be the wrong fix (it leaves FXAA/dithering/gamma-encoding
        // running on the target).
        val r = renderer("RefractionPass.kt")
        val t = renderer("OffscreenRenderTarget2D.kt")
        assertTrue(
            "refraction View disables post-processing",
            r.contains("view.isPostProcessingEnabled = false"),
        )
        assertTrue(
            "RefractionPass delegates offscreen 2D target lifecycle to OffscreenRenderTarget2D",
            "OffscreenRenderTarget2D(engine, view, textureDestroyer)" in r,
        )
        assertTrue(
            "OffscreenRenderTarget2D checks color renderability via isTextureFormatMipmappable before choosing R11F_G11F_B10F with RGBA8 fallback",
            t.contains("Texture.isTextureFormatMipmappable(engine, Texture.InternalFormat.R11F_G11F_B10F)") &&
                t.contains("Texture.InternalFormat.R11F_G11F_B10F") &&
                t.contains("Texture.InternalFormat.RGBA8") &&
                t.contains("resolvedColorFormat = Texture.InternalFormat.RGBA8"),
        )
        assertTrue(
            "OffscreenRenderTarget2D cleans up partial target resources and resets dimensions on allocation failure",
            t.contains("color?.let { engine.destroyTexture(it) }") &&
                t.contains("depth?.let { engine.destroyTexture(it) }") &&
                t.contains("targetWidth = 0") &&
                t.contains("targetHeight = 0"),
        )
    }

    @Test fun worldRendererBindsRefractionTextureToBothWaters() {
        val r = renderer("WorldRenderer.kt")
        assertTrue(
            "syncEnvironment dispatches mono refraction via bindWaterRefractionMap",
            r.contains("bindWaterRefractionMap(activeMonoRefraction)"),
        )
        assertTrue(
            "bindWaterRefractionMap forwards to EnvironmentRenderer",
            r.contains("environmentRenderer.bindRefractionMap(texture)"),
        )
        assertTrue(
            "bindWaterRefractionMap forwards to WaterPrimRenderer",
            r.contains("waterPrimRenderer.bindRefractionMap(texture)"),
        )
        assertTrue(
            "mono refraction target bound after rendering refraction pass",
            r.contains("bindWaterRefractionMap(refractionPass.texture)"),
        )
    }

    @Test fun refractionSamplerClampsToEdgeWithoutMipmaps() {
        val m = renderer("Materials.kt")
        assertTrue(
            "Materials defines clampLinearSampler with LINEAR + CLAMP_TO_EDGE",
            m.contains(
                "val clampLinearSampler = TextureSampler(TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE)",
            ),
        )
        val driver = renderer("WaterMaterialDriver.kt")
        val env = renderer("EnvironmentRenderer.kt")
        val prim = renderer("WaterPrimRenderer.kt")
        assertTrue(
            "WaterMaterialDriver binds uRefractionMap with clampLinearSampler",
            driver.contains("waterMi.setParameter(\"uRefractionMap\", bind.texture, materials.clampLinearSampler)") &&
                driver.contains("waterMi.setParameter(\"uRefractionMap\", materials.white, materials.clampLinearSampler)"),
        )
        assertTrue(
            "WaterMaterialDriver never binds uRefractionMap with repeating mipmap sampler",
            !driver.contains("setParameter(\"uRefractionMap\", bind.texture, materials.sampler)") &&
                !driver.contains("setParameter(\"uRefractionMap\", materials.white, materials.sampler)"),
        )
        assertTrue(
            "EnvironmentRenderer delegates uRefractionMap to WaterMaterialDriver",
            !env.contains("setParameter(\"uRefractionMap\""),
        )
        assertTrue(
            "WaterPrimRenderer delegates uRefractionMap to WaterMaterialDriver",
            !prim.contains("setParameter(\"uRefractionMap\""),
        )
    }

    @Test fun surfaceChangedUnbindsAndRebindsRefractionMap() {
        val r = renderer("WorldRenderer.kt")
        val start = r.indexOf("override fun surfaceChanged(")
        val end = r.indexOf("override fun surfaceDestroyed(")
        assertTrue("surfaceChanged present", start >= 0 && end > start)
        val body = r.substring(start, end)
        val unbindAt = body.indexOf("bindWaterRefractionMap(null)")
        val resizeAt = body.indexOf("refractionPass.resize(width, height)")
        val stereoResetAt = body.indexOf("stereoRefractionWidth = 0")
        assertTrue("unbinds before resize", unbindAt in 0 until resizeAt)
        assertTrue("defers stereo target resize until stereo mode is active", stereoResetAt > resizeAt)
        assertTrue(
            "rebinds mono refraction target in doFrame after live pass render",
            r.contains("refractionPass.render(renderer)") && r.contains("bindWaterRefractionMap(refractionPass.texture)"),
        )
    }

    @Test fun refractionPassDisablesShadowing() {
        val r = renderer("RefractionPass.kt")
        assertTrue(
            "refraction View disables shadow-map rendering",
            r.contains("view.isShadowingEnabled = false"),
        )
    }

    @Test fun worldRendererGatesRefractionPassOnFrustumVisibilityAndLowBudget() {
        val r = renderer("WorldRenderer.kt")
        assertTrue(
            "WorldRenderer gates refraction pass on FilamentRenderPolicy.isWaterVisibleInFrustum",
            r.contains("FilamentRenderPolicy.isWaterVisibleInFrustum("),
        )
        assertTrue(
            "WorldRenderer passes activeWaterPrimBounds into water visibility check",
            r.contains("waterPrimRenderer.activeWaterPrimBounds"),
        )
        assertTrue(
            "WorldRenderer passes isEyeInsideAnyWaterPrim guardrail into water visibility check",
            r.contains("waterPrimRenderer.isEyeInsideAnyWaterPrim"),
        )
        assertTrue(
            "WorldRenderer falls back to analytic water during low-budget CONSERVE frames",
            r.contains("AdaptiveFrameGovernor.BudgetTier.CONSERVE"),
        )
        assertTrue(
            "WorldRenderer binds null refraction map when culled or in battery saver and restores refractionPass.texture when visible",
            r.contains("bindWaterRefractionMap(null)") &&
                r.contains("bindWaterRefractionMap(refractionPass.texture)"),
        )
    }

    @Test fun refractionPassAllocatesLazilyAndReleasesTargetsAfterUnbind() {
        val passSrc = renderer("RefractionPass.kt")
        val targetSrc = renderer("OffscreenRenderTarget2D.kt")
        val resizeStart = passSrc.indexOf("fun resize(")
        val renderStart = passSrc.indexOf("fun render(")
        val releaseStart = passSrc.indexOf("fun releaseTarget()")
        assertTrue(
            "RefractionPass defines resize(), render(), and releaseTarget()",
            resizeStart in 0 until renderStart && renderStart < releaseStart,
        )
        val resizeBody = passSrc.substring(resizeStart, renderStart)
        assertTrue(
            "RefractionPass.resize() delegates dimension recording to OffscreenRenderTarget2D.setRequestedSize()",
            "target.setRequestedSize(" in resizeBody,
        )
        assertFalse(
            "RefractionPass.resize() must not eagerly build Texture or RenderTarget handles",
            "Texture.Builder()" in resizeBody || "RenderTarget.Builder()" in resizeBody,
        )
        val renderBody = passSrc.substring(renderStart, releaseStart)
        assertTrue(
            "RefractionPass.render() lazily allocates targets via OffscreenRenderTarget2D.ensureTarget()",
            renderBody.contains("target.ensureTarget()"),
        )

        val setSizeStart = targetSrc.indexOf("fun setRequestedSize(")
        val ensureStart = targetSrc.indexOf("fun ensureTarget()")
        assertTrue(
            "OffscreenRenderTarget2D defines setRequestedSize() before ensureTarget()",
            setSizeStart in 0 until ensureStart,
        )
        val setSizeBody = targetSrc.slice(setSizeStart until ensureStart)
        assertFalse(
            "OffscreenRenderTarget2D.setRequestedSize() must not eagerly build Texture or RenderTarget handles",
            "Texture.Builder()" in setSizeBody || "RenderTarget.Builder()" in setSizeBody,
        )

        val worldSrc = renderer("WorldRenderer.kt")
        val releaseFnStart = worldSrc.indexOf("private fun releaseRefractionTargets()")
        val releaseFnEnd = worldSrc.indexOf("private val currentVSyncDecision:", startIndex = releaseFnStart)
        assertTrue("WorldRenderer defines releaseRefractionTargets()", releaseFnStart in 0 until releaseFnEnd)
        val releaseFnBody = worldSrc.substring(releaseFnStart, releaseFnEnd)
        val unbindIdx = releaseFnBody.indexOf("bindWaterRefractionMap(null)")
        val releaseMonoIdx = releaseFnBody.indexOf("refractionPass.releaseTarget()")
        assertTrue(
            "releaseRefractionTargets() must unbind uRefractionMap before calling releaseTarget()",
            unbindIdx in 0 until releaseMonoIdx,
        )
        assertTrue(
            "WorldRenderer checks shouldReleaseRefractionTarget when refraction is inactive",
            worldSrc.contains("FilamentRenderPolicy.shouldReleaseRefractionTarget(shadowDetail, powerPolicy)"),
        )
    }

    @Test fun activeRefractionOutputsUnitAlphaToPreventGhosting() {
        assertTrue(
            "water.mat tracks refractionActive inside the uUseRefraction block",
            src.contains("bool refractionActive = false;") && src.contains("refractionActive = true;"),
        )
        assertTrue(
            "water.mat outputs alpha = 1.0 when refraction is active and preserves analytic opacity/reflectance fallback",
            src.contains("float opacity = clamp(1.0 - exp(-materialParams.uFogDensity * 0.6 / facing), 0.45, 0.97);") &&
                src.contains("float alpha = refractionActive ? 1.0 : clamp(max(opacity, reflectance), 0.0, 1.0);"),
        )
    }
}
